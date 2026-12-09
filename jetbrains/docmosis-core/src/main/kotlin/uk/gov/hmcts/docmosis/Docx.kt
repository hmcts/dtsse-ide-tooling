package uk.gov.hmcts.docmosis

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.IdentityHashMap
import java.util.regex.Pattern

private const val COMMENT = "comment"
private const val FIELD = "field"

class DocxError(message: String, val exitCode: Int = 2, val details: List<String>? = null) : Exception(message)

data class TemplatePart(val name: String, val xml: String)

/** The document, header and footer parts of a template, document first. [path] is empty for a template built in memory. */
data class Template(val path: String = "", val parts: List<TemplatePart>)

/** A node of the instruction tree. [fieldKind] is set on fields; [end] is the location of a block's `es_`/`er_`. */
class TreeNode(
    override val type: String,
    override val text: String,
    override val dataRefs: List<String>,
    override val children: MutableList<TreeNode>,
    override val location: NodeLocation,
    override val row: Boolean? = null,
    val fieldKind: String? = null,
    var end: NodeLocation? = null,
) : InstructionNode

data class PartTree(val part: String, val children: List<TreeNode>)

object Docx {
    const val ELSE_MARK = "\u0001"

    private const val WS = """\t\n\u000b\f\r \u00a0\u1680\u2000-\u200a\u2028\u2029\u202f\u205f\u3000\ufeff"""
    private const val S = "[$WS]"
    private const val NS = "[^$WS]"
    private const val DOLLAR = "\\$"
    private const val SEGMENT = "[A-Za-z_]\\w*"
    private const val STEP = "(?:$S*\\.$S*$SEGMENT|$S*\\[$S*\\d+$S*\\])"
    private const val NAME = "(?:$DOLLAR(?:root|parent|this)$STEP+|$SEGMENT$STEP*)"

    private val CONTENT_PART = Regex("^word/(document|header\\d*|footer\\d*)\\.xml\\z")

    private fun isJsSpace(c: Char): Boolean =
        c == '\t' || c == '\n' || c == '\u000b' || c == '\u000c' || c == '\r' || c == ' ' || c == '\u00a0' || c == '\u1680' ||
            c in '\u2000'..'\u200a' || c == '\u2028' || c == '\u2029' || c == '\u202f' || c == '\u205f' || c == '\u3000' || c == '\ufeff'

    private fun jsTrim(s: String): String = s.trim(::isJsSpace)

    // ---------- template access ----------

    private fun walkDir(dir: Path, prefix: String = ""): List<String> {
        val out = ArrayList<String>()
        val here = if (prefix.isEmpty()) dir else dir.resolve(prefix)
        val names = Files.list(here).use { s -> s.map { it.fileName.toString() }.sorted().toList() }
        for (name in names) {
            if (prefix.isEmpty() && name.startsWith(".docx-")) continue
            val rel = if (prefix.isEmpty()) name else "$prefix/$name"
            if (Files.isDirectory(dir.resolve(rel))) out.addAll(walkDir(dir, rel)) else out.add(rel)
        }
        return out
    }

    private fun partOrder(n: String): Int = if (n == "word/document.xml") 0 else if (n.contains("header")) 1 else 2

    private fun digitRunEnd(s: String, from: Int): Int {
        var end = from
        while (end < s.length && s[end].isDigit()) end++
        return end
    }

    private fun compareDigitRuns(a: String, b: String): Int {
        val x = a.trimStart('0')
        val y = b.trimStart('0')
        return if (x.length != y.length) x.length.compareTo(y.length) else x.compareTo(y)
    }

    /** Orders names as `localeCompare` with numeric collation does: runs of digits by value. */
    private fun numericCompare(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            if (a[i].isDigit() && b[j].isDigit()) {
                val ie = digitRunEnd(a, i)
                val je = digitRunEnd(b, j)
                val c = compareDigitRuns(a.substring(i, ie), b.substring(j, je))
                if (c != 0) return c
                i = ie
                j = je
            } else {
                val c = a[i].lowercaseChar().compareTo(b[j].lowercaseChar())
                if (c != 0) return c
                i++
                j++
            }
        }
        val rest = (a.length - i).compareTo(b.length - j)
        return if (rest != 0) rest else a.compareTo(b)
    }

    /** The document, header and footer parts of a .docx file or a folder made by [unpack], document first. */
    fun readTemplate(path: Path): Template {
        val p = path.toString()
        if (!Files.exists(path)) throw DocxError("no such file: $p")
        val isDir = Files.isDirectory(path)
        val zipped = if (isDir) null else Zip.open(path).associateBy { it.name }
        val names = if (isDir) walkDir(path) else zipped!!.keys.toList()
        if ("word/document.xml" !in names) throw DocxError("$p has no word/document.xml, so it isn't a .docx")
        val parts =
            names.filter { CONTENT_PART.containsMatchIn(it) }
                .sortedWith { a, b -> partOrder(a).compareTo(partOrder(b)).takeIf { it != 0 } ?: numericCompare(a, b) }
        val read = { n: String ->
            val bytes = if (isDir) Files.readAllBytes(path.resolve(n)) else zipped!![n]!!.read()
            String(bytes, StandardCharsets.UTF_8)
        }
        return Template(p, parts.map { TemplatePart(it, read(it)) })
    }

    fun readTemplate(path: String): Template = readTemplate(Path.of(path))

    // ---------- XML model ----------

    private val ENTITIES = mapOf("lt" to "<", "gt" to ">", "amp" to "&", "quot" to "\"", "apos" to "'")
    private val ENTITY_REF = Regex("&(#[xX][0-9a-fA-F]+|#[0-9]+|\\w+);")

    private fun decode(s: String): String =
        ENTITY_REF.replace(s) { m ->
            val e = m.groupValues[1]
            if (e[0] == '#') {
                val cp = if (e[1] == 'x' || e[1] == 'X') e.substring(2).toLongOrNull(16) else e.substring(1).toLongOrNull(10)
                if (cp == null || cp > 0x10ffff) m.value else String(Character.toChars(cp.toInt()))
            } else {
                ENTITIES[e] ?: m.value
            }
        }

    private class Run(val n: Int)

    private sealed interface Block

    private interface Container {
        fun add(block: Block)
    }

    private class Body : Container {
        val children = ArrayList<Block>()

        override fun add(block: Block) {
            children.add(block)
        }
    }

    private class Table(val n: Int) : Block, Container {
        val rows = ArrayList<Row>()
        var rowCount = 0
        var cellCount = 0

        override fun add(block: Block) = throw IllegalStateException("content directly inside a table")
    }

    private class Row(val n: Int) : Container {
        val cells = ArrayList<Cell>()

        override fun add(block: Block) = throw IllegalStateException("content directly inside a table row")
    }

    private class Cell(val n: Int) : Container {
        val children = ArrayList<Block>()

        override fun add(block: Block) {
            children.add(block)
        }
    }

    private class Para(val n: Int, val where: List<CellRef>) : Block, Container {
        val text = StringBuilder()
        val chars = ArrayList<Run>()
        val offsets = ArrayList<Int>()
        var runCount = 0
        val children = ArrayList<Block>()

        override fun add(block: Block) {
            children.add(block)
        }

        fun addText(s: String, run: Run, at: Int) {
            text.append(s)
            for (i in s.indices) {
                chars.add(run)
                offsets.add(at)
            }
        }
    }

    private class TagMatch(val close: Boolean, val name: String, val attrsStart: Int, val attrsEnd: Int, val selfClose: Boolean, val end: Int)

    private fun isNameChar(c: Char): Boolean = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_' || c == ':' || c == '.' || c == '-'

    private class TagHead(val close: Boolean, val name: String, val attrsEnd: Int)

    /** The closing slash and name of the tag at [pos] (which holds `<`), null when no name starts there. */
    private fun tagHead(xml: String, pos: Int, firstChar: (Char) -> Boolean): TagHead? {
        var p = pos + 1
        val close = p < xml.length && xml[p] == '/'
        if (close) p++
        val nameStart = p
        if (p >= xml.length || !firstChar(xml[p])) return null
        while (p < xml.length && isNameChar(xml[p])) p++
        return TagHead(close, xml.substring(nameStart, p), p)
    }

    /** A tag at [pos] (which holds `<`): a name, then attributes with quoted values, up to the first unquoted `>`. */
    private fun tagAt(xml: String, pos: Int, firstChar: (Char) -> Boolean): TagMatch? {
        val head = tagHead(xml, pos, firstChar) ?: return null
        val close = head.close
        val name = head.name
        val attrsStart = head.attrsEnd
        var p = attrsStart
        while (p < xml.length) {
            val ch = xml[p]
            if (ch == '/' && p + 1 < xml.length && xml[p + 1] == '>') return TagMatch(close, name, attrsStart, p, true, p + 2)
            if (ch == '>') return TagMatch(close, name, attrsStart, p, false, p + 1)
            if (ch == '"' || ch == '\'') {
                val q = xml.indexOf(ch, p + 1)
                if (q < 0) return null
                p = q + 1
            } else {
                p++
            }
        }
        return null
    }

    private class ParsedPart(val root: Body, val paras: List<Para>)

    /**
     * Builds the body as a tree of tables, rows, cells and paragraphs. Each paragraph keeps its text, the run each
     * character came from, and where non-run elements interrupt it.
     */
    private fun parsePart(xml: String): ParsedPart = PartParser(xml).parse()

    private class PartParser(private val xml: String) {
        private val root = Body()
        private val containers = ArrayList<Container>().apply { add(root) }
        private val tables = ArrayList<Table>()
        private val paras = ArrayList<Para>()
        private var pCount = 0
        private var tCount = 0
        private var para: Para? = null
        private var run: Run? = null
        private var inText = false
        private var skipDepth = 0
        private var tabsDepth = 0

        // A paragraph can sit inside a run (a text box in a w:drawing), so opening one saves the outer paragraph and run, and closing it restores them.
        private val paraStack = ArrayList<Triple<Para?, Run?, Boolean>>()

        fun parse(): ParsedPart {
            var pos = 0
            while (pos < xml.length) {
                pos = if (xml[pos] != '<') readText(pos) else readMarkup(pos)
            }
            return ParsedPart(root, paras)
        }

        private fun top(): Container = containers.last()

        private fun tablePath(): List<CellRef> = tables.map { CellRef(it.n, it.rowCount, it.cellCount) }

        private fun pop() {
            if (containers.size > 1) containers.removeAt(containers.size - 1)
        }

        private fun readText(pos: Int): Int {
            var e = xml.indexOf('<', pos)
            if (e < 0) e = xml.length
            val p = para
            val r = run
            if (skipDepth == 0 && p != null && inText && r != null) p.addText(decode(xml.substring(pos, e)), r, pos)
            return e
        }

        /** Handles the tag at [pos] and returns where scanning resumes. */
        private fun readMarkup(pos: Int): Int {
            skipComment(pos)?.let { return it }
            val tag = tagAt(xml, pos) { isNameChar(it) } ?: return pos + 1
            handleTag(tag, pos)
            return tag.end
        }

        /** The position after a comment or processing instruction at [pos], null when there is none or it is unterminated. */
        private fun skipComment(pos: Int): Int? {
            val (opening, terminator) =
                when {
                    xml.startsWith("<!--", pos) -> "<!--" to "-->"
                    xml.startsWith("<?", pos) -> "<?" to "?>"
                    else -> return null
                }
            val e = xml.indexOf(terminator, pos + opening.length)
            return if (e >= 0) e + terminator.length else null
        }

        private fun handleTag(tag: TagMatch, index: Int) {
            val name = tag.name
            if (skipDepth > 0) {
                if (name == "mc:Fallback") skipDepth += if (tag.close) -1 else if (tag.selfClose) 0 else 1
                return
            }
            if (name == "mc:Fallback" && !tag.close && !tag.selfClose) {
                skipDepth = 1
                return
            }
            if (tag.close) closeTag(name) else openTag(name, tag.selfClose, index)
        }

        private fun closeTag(name: String) {
            when (name) {
                "w:tbl" -> {
                    if (tables.isNotEmpty()) tables.removeAt(tables.size - 1)
                    pop()
                }
                "w:tr", "w:tc" -> pop()
                "w:p" -> {
                    val outer = if (paraStack.isEmpty()) null else paraStack.removeAt(paraStack.size - 1)
                    para = outer?.first
                    run = outer?.second
                    inText = outer?.third ?: false
                    pop()
                }
                "w:tabs" -> tabsDepth = maxOf(0, tabsDepth - 1)
                "w:r" -> run = null
                "w:t" -> inText = false
            }
        }

        private fun openTag(name: String, selfClose: Boolean, index: Int) {
            when (name) {
                "w:tbl" -> if (!selfClose) openTable()
                "w:tr" -> if (!selfClose) openRow()
                "w:tc" -> if (!selfClose) openCell()
                "w:p" -> openParagraph(selfClose)
                "w:r" -> para?.let { p -> if (!selfClose) run = Run(p.runCount++) }
                "w:t" -> if (!selfClose) inText = true
                "w:tabs" -> if (!selfClose) tabsDepth += 1
                "w:tab" -> if (tabsDepth == 0) addText("\t", index)
                "w:br", "w:cr" -> addText("\n", index)
                "w:noBreakHyphen" -> addText("-", index)
            }
        }

        private fun addText(s: String, at: Int) {
            val p = para
            val r = run
            if (p != null && r != null) p.addText(s, r, at)
        }

        private fun openTable() {
            val t = Table(++tCount)
            top().add(t)
            tables.add(t)
            containers.add(t)
        }

        private fun openRow() {
            val t = tables.last()
            t.rowCount += 1
            t.cellCount = 0
            val r = Row(t.rowCount)
            t.rows.add(r)
            containers.add(r)
        }

        private fun openCell() {
            val t = tables.last()
            t.cellCount += 1
            val c = Cell(t.cellCount)
            (top() as? Row ?: throw IllegalStateException("cell outside a row")).cells.add(c)
            containers.add(c)
        }

        private fun openParagraph(selfClose: Boolean) {
            val p = Para(++pCount, tablePath())
            top().add(p)
            paras.add(p)
            if (selfClose) return
            paraStack.add(Triple(para, run, inText))
            para = p
            run = null
            inText = false
            containers.add(p)
        }
    }

    private fun locate(p: Para): String {
        val cells = p.where.joinToString(">") { "t${it.table}.r${it.row}.c${it.cell}" }
        return if (cells.isNotEmpty()) "p${p.n} $cells" else "p${p.n}"
    }

    // ---------- Docmosis instructions ----------

    private class Kind(val kind: String, val name: String? = null, val sub: String? = null)

    private val KEYWORD = Regex("^(cs|cr|rs|rr|es|er)_(.*)\\z", RegexOption.DOT_MATCHES_ALL)
    private val ELSE_TAG = Regex("^else(_.*)?\\z", RegexOption.DOT_MATCHES_ALL)
    private val PREFIXED = Regex("^(op|link|ref|html|image|img|bookmark|md):")

    /** Kinds: cs (conditional section), cr (conditional row), rs (repeating section), rr (repeating row), es / er (section / row end), else, field. */
    private fun classify(body: String): Kind {
        val b = jsTrim(body)
        KEYWORD.find(b)?.let { return Kind(it.groupValues[1], it.groupValues[2]) }
        if (ELSE_TAG.containsMatchIn(b)) return Kind("else", b.substring(minOf(5, b.length)))
        if (b.startsWith("/*")) return Kind(COMMENT)
        if (b.startsWith("$")) return Kind(FIELD, sub = "variable")
        if (b.startsWith("{")) return Kind(FIELD, sub = "expression")
        PREFIXED.find(b)?.let { return Kind(FIELD, sub = it.groupValues[1]) }
        return Kind(FIELD, sub = "")
    }

    private val STARTS = setOf("cs", "cr", "rs", "rr")

    private class Ins(
        val part: String,
        val para: Para,
        val at: Int,
        val loc: String,
        val where: List<CellRef>,
        val text: String,
        val kind: String,
        val name: String?,
        val sub: String?,
    ) {
        var path: List<String> = emptyList()
        var depth = 0
        var inElse = false
        var start: Ins? = null
        var end: Ins? = null
    }

    /** Where the `>>` closing the instruction opened at [open] starts, or -1; a comment instruction ends at its first star-slash-then-`>>`. */
    private fun instructionClose(t: String, open: Int, comment: Boolean): Int {
        val commentEnd = if (comment) t.indexOf("*/>>", open) else -1
        return if (comment && commentEnd >= 0) commentEnd + 2 else t.indexOf(">>", open + 2)
    }

    private fun instructionsOf(part: TemplatePart): List<Ins> {
        val paras = parsePart(part.xml).paras
        val found = ArrayList<Ins>()
        for (p in paras) {
            val t = p.text.toString()
            var i = t.indexOf("<<")
            while (i >= 0) {
                val comment = t.startsWith("<</*", i)
                val close = instructionClose(t, i, comment)
                val next = t.indexOf("<<", i + 2)
                if (close < 0 || (next in 0 until close && !comment)) {
                    i = next
                    continue
                }
                val end = close + 2
                val body = t.substring(i + 2, close)
                val cls = classify(body)
                found.add(Ins(part.name, p, p.offsets[i], locate(p), p.where, body, cls.kind, cls.name, cls.sub))
                i = t.indexOf("<<", end)
            }
        }
        // Paragraphs are listed as they open, so a text box's paragraph comes after the text of the paragraph around it; the XML offset puts instructions back in document order.
        return found.sortedBy { it.at }
    }

    /** Pairs starts with ends. Returns the instructions with depth and block links. */
    private fun structure(part: TemplatePart): List<Ins> {
        val found = instructionsOf(part)
        val stack = ArrayList<Ins>()
        for (ins in found) {
            ins.path = stack.map { if (it.inElse) "${it.text}$ELSE_MARK" else it.text }
            ins.depth = stack.size
            when (ins.kind) {
                in STARTS -> stack.add(ins)
                "else" -> markElse(stack, ins)
                "es", "er" -> closeBlock(stack, ins)
            }
        }
        return found
    }

    private fun markElse(stack: MutableList<Ins>, ins: Ins) {
        ins.depth = maxOf(0, stack.size - 1)
        stack.lastOrNull()?.inElse = true
    }

    /** Pops the block [ins] ends; an end naming an outer block closes everything inside it too. */
    private fun closeBlock(stack: MutableList<Ins>, ins: Ins) {
        ins.depth = maxOf(0, stack.size - 1)
        ins.path = ins.path.dropLast(1)
        val open = stack.lastOrNull() ?: return
        val named = if (!ins.name.isNullOrEmpty() && !ins.name.startsWith("{")) ins.name else ""
        if (named.isNotEmpty() && open.name != named) {
            val deeper = stack.indexOfLast { it.name == named }
            if (deeper >= 0) {
                while (stack.size > deeper) stack.removeAt(stack.size - 1)
                return
            }
        }
        stack.removeAt(stack.size - 1)
        open.end = ins
        ins.start = open
    }

    // ---------- data references ----------

    private val NOT_DATA = setOf("true", "false", "null", "and", "or", "not", "eq", "ne", "lt", "gt", "le", "ge", "in", "empty", "instanceof", "new")
    private const val ANY = "[^\\n\\r\\u2028\\u2029]"
    private val TOKEN =
        Pattern.compile(
            "'(?:[^'\\\\]++|\\\\$ANY)*+'|\"(?:[^\"\\\\]++|\\\\$ANY)*+\"|‘[^’]*+’|“[^”]*+”|\\d+(?:\\.\\d+)?|$NAME|$DOLLAR[A-Za-z_]\\w*$STEP*|$NS",
        )
    private val LEADING_LETTER = Regex("^[A-Za-z_]")
    private val SCOPE_START = Regex("^$DOLLAR(?:root|parent|this)$S*[.\\[]")
    private val SCOPE_ONLY = Regex("^$DOLLAR(?:root|parent|this)\\z")
    private val PAREN_NEXT = Regex("^$S*\\(")
    private val ELSE_START = Regex("^else(_|\\z)")
    private val ASSIGN = Regex("^$DOLLAR[A-Za-z_]\\w*$S*=(?!=)")
    private val WHITESPACE = Regex("$S+")

    /**
     * The data names an instruction reads: function names, string literals, numbers, keywords, operators and $variables
     * are dropped. A dotted name stays whole (address.line1), and a method call keeps its target (items.size() reads
     * items). A name reached through a scope prefix keeps it in the string ($root.caseRef, $parent.court.name,
     * $this.role). Bare names are read from the current repeat item only.
     */
    fun dataRefs(instruction: String): List<String> {
        var b = jsTrim(instruction)
        if (b.startsWith("/*")) return emptyList()
        b = withoutKeyword(b) ?: return emptyList()
        ASSIGN.find(b)?.let { b = b.substring(it.value.length) }

        val refs = ArrayList<String>()
        val m = TOKEN.matcher(b)
        var from = 0
        while (from <= b.length && m.find(from)) {
            val tok = m.group()
            from = m.end()
            val name = refName(tok, b, from)
            if (name != null && name !in refs) refs.add(name)
        }
        return refs
    }

    /** The instruction without its `cs_`/`rr_`-style keyword, `else`, or `link:`-style prefix; null for a block end, which reads nothing. */
    private fun withoutKeyword(b: String): String? {
        val kw = KEYWORD.find(b)
        return when {
            kw != null -> if (kw.groupValues[1] == "es" || kw.groupValues[1] == "er") null else kw.groupValues[2]
            ELSE_START.containsMatchIn(b) -> b.substring(minOf(5, b.length))
            PREFIXED.containsMatchIn(b) -> PREFIXED.replaceFirst(b, "")
            else -> b
        }
    }

    /** The data name a token stands for, null when it is a function, keyword or anything else that is not data; [from] is where the token ends in [b]. */
    private fun refName(tok: String, b: String, from: Int): String? {
        if (!LEADING_LETTER.containsMatchIn(tok) && !SCOPE_START.containsMatchIn(tok)) return null
        var name = WHITESPACE.replace(tok, "")
        if (PAREN_NEXT.containsMatchIn(b.substring(from))) {
            val dot = name.lastIndexOf('.')
            if (dot < 0) return null
            name = name.substring(0, dot)
            if (SCOPE_ONLY.containsMatchIn(name)) return null
        }
        return if (name.lowercase() in NOT_DATA) null else name
    }

    // ---------- API ----------

    private fun partsOf(template: Template): List<TemplatePart> = template.parts

    private fun locationOf(part: TemplatePart, ins: Ins) = NodeLocation(part.name, ins.para.n, ins.loc, ins.where)

    private val TREE_TYPE = mapOf("cs" to "condition", "cr" to "condition", "rs" to "repeat", "rr" to "repeat", "else" to "else", COMMENT to COMMENT, FIELD to FIELD)

    fun templateInstructions(template: Path): List<TreeNode> = templateInstructions(readTemplate(template))

    /** Every part's top-level instruction nodes in one list, the input `inferSchema` takes. */
    fun templateInstructions(template: Template): List<TreeNode> = instructionTree(template).flatMap { it.children }

    fun instructionTree(template: Path): List<PartTree> = instructionTree(readTemplate(template))

    /**
     * The instructions as a tree, one root per part. Conditions and repeats hold what is inside them as children; an
     * else node, a child of its condition, holds the else branch. Unbalanced blocks don't throw: [check] reports them.
     */
    fun instructionTree(template: Template): List<PartTree> = partsOf(template).map { partTree(it) }

    private class Level(val ins: Ins?, var container: MutableList<TreeNode>)

    private fun partTree(part: TemplatePart): PartTree {
        val rootChildren = ArrayList<TreeNode>()
        val stack = ArrayList<Level>().apply { add(Level(null, rootChildren)) }
        val nodeOf = IdentityHashMap<Ins, TreeNode>()
        for (ins in structure(part)) {
            if (ins.kind == "es" || ins.kind == "er") endNode(part, ins, stack, nodeOf) else addNode(part, ins, stack, nodeOf)
        }
        return PartTree(part.name, rootChildren)
    }

    private fun endNode(part: TemplatePart, ins: Ins, stack: MutableList<Level>, nodeOf: Map<Ins, TreeNode>) {
        val open = ins.start?.let { nodeOf[it] } ?: return
        open.end = locationOf(part, ins)
        val i = stack.indexOfFirst { it.ins === ins.start }
        if (i > 0) while (stack.size > i) stack.removeAt(stack.size - 1)
    }

    private fun addNode(part: TemplatePart, ins: Ins, stack: MutableList<Level>, nodeOf: MutableMap<Ins, TreeNode>) {
        val node =
            TreeNode(
                TREE_TYPE.getValue(ins.kind), ins.text, dataRefs(ins.text), ArrayList(), locationOf(part, ins),
                row = if (ins.kind == "cr" || ins.kind == "rr") true else null,
                fieldKind = if (ins.kind == FIELD) ins.sub else null,
            )
        val top = stack.last()
        if (ins.kind == "else") {
            val block = top.ins?.let { nodeOf[it] }
            if (block != null) {
                block.children.add(node)
                top.container = node.children
                return
            }
        }
        top.container.add(node)
        if (ins.kind in STARTS) {
            nodeOf[ins] = node
            stack.add(Level(ins, node.children))
        }
    }
}
