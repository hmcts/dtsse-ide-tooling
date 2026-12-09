package uk.gov.hmcts.docmosis

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.IdentityHashMap
import java.util.regex.Pattern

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

    /** Orders names as `localeCompare` with numeric collation does: runs of digits by value. */
    private fun numericCompare(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            if (a[i].isDigit() && b[j].isDigit()) {
                var ie = i
                while (ie < a.length && a[ie].isDigit()) ie++
                var je = j
                while (je < b.length && b[je].isDigit()) je++
                val x = a.substring(i, ie).trimStart('0')
                val y = b.substring(j, je).trimStart('0')
                val c = if (x.length != y.length) x.length.compareTo(y.length) else x.compareTo(y)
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

    /** A tag at [pos] (which holds `<`): a name, then attributes with quoted values, up to the first unquoted `>`. */
    private fun tagAt(xml: String, pos: Int, firstChar: (Char) -> Boolean): TagMatch? {
        var p = pos + 1
        val close = p < xml.length && xml[p] == '/'
        if (close) p++
        val nameStart = p
        if (p >= xml.length || !firstChar(xml[p])) return null
        while (p < xml.length && isNameChar(xml[p])) p++
        val name = xml.substring(nameStart, p)
        val attrsStart = p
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
    private fun parsePart(xml: String): ParsedPart {
        val root = Body()
        val containers = ArrayList<Container>().apply { add(root) }
        val tables = ArrayList<Table>()
        val paras = ArrayList<Para>()
        var pCount = 0
        var tCount = 0
        var para: Para? = null
        var run: Run? = null
        var inText = false
        var skipDepth = 0
        var tabsDepth = 0
        // A paragraph can sit inside a run (a text box in a w:drawing), so opening one saves the outer paragraph and run, and closing it restores them.
        val paraStack = ArrayList<Triple<Para?, Run?, Boolean>>()

        fun top(): Container = containers.last()
        fun tablePath(): List<CellRef> = tables.map { CellRef(it.n, it.rowCount, it.cellCount) }
        fun pop() {
            if (containers.size > 1) containers.removeAt(containers.size - 1)
        }

        var pos = 0
        val len = xml.length
        while (pos < len) {
            if (xml[pos] != '<') {
                var e = xml.indexOf('<', pos)
                if (e < 0) e = len
                if (skipDepth == 0 && para != null && inText && run != null) para.addText(decode(xml.substring(pos, e)), run, pos)
                pos = e
                continue
            }
            if (xml.startsWith("<!--", pos)) {
                val e = xml.indexOf("-->", pos + 4)
                if (e >= 0) {
                    pos = e + 3
                    continue
                }
            } else if (xml.startsWith("<?", pos)) {
                val e = xml.indexOf("?>", pos + 2)
                if (e >= 0) {
                    pos = e + 2
                    continue
                }
            }
            val tag = tagAt(xml, pos) { isNameChar(it) }
            if (tag == null) {
                pos++
                continue
            }
            val index = pos
            val tokEnd = tag.end
            pos = tokEnd
            val name = tag.name
            val close = tag.close
            val selfClose = tag.selfClose

            if (skipDepth > 0) {
                if (name == "mc:Fallback") skipDepth += if (close) -1 else if (selfClose) 0 else 1
                continue
            }
            if (name == "mc:Fallback" && !close && !selfClose) {
                skipDepth = 1
                continue
            }

            if (close) {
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
                continue
            }

            when (name) {
                "w:tbl" -> {
                    if (selfClose) continue
                    val t = Table(++tCount)
                    top().add(t)
                    tables.add(t)
                    containers.add(t)
                }
                "w:tr" -> {
                    if (selfClose) continue
                    val t = tables.last()
                    t.rowCount += 1
                    t.cellCount = 0
                    val r = Row(t.rowCount)
                    t.rows.add(r)
                    containers.add(r)
                }
                "w:tc" -> {
                    if (selfClose) continue
                    val t = tables.last()
                    t.cellCount += 1
                    val c = Cell(t.cellCount)
                    (top() as? Row ?: throw IllegalStateException("cell outside a row")).cells.add(c)
                    containers.add(c)
                }
                "w:p" -> {
                    val p = Para(++pCount, tablePath())
                    top().add(p)
                    paras.add(p)
                    if (selfClose) continue
                    paraStack.add(Triple(para, run, inText))
                    para = p
                    run = null
                    inText = false
                    containers.add(p)
                }
                "w:r" -> {
                    if (para == null || selfClose) continue
                    run = Run(para.runCount++)
                }
                "w:t" -> if (!selfClose) inText = true
                "w:tabs" -> if (!selfClose) tabsDepth += 1
                "w:tab" -> if (run != null && para != null && tabsDepth == 0) para.addText("\t", run, index)
                "w:br", "w:cr" -> if (run != null && para != null) para.addText("\n", run, index)
                "w:noBreakHyphen" -> if (run != null && para != null) para.addText("-", run, index)
            }
        }
        return ParsedPart(root, paras)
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
        if (b.startsWith("/*")) return Kind("comment")
        if (b.startsWith("$")) return Kind("field", sub = "variable")
        if (b.startsWith("{")) return Kind("field", sub = "expression")
        PREFIXED.find(b)?.let { return Kind("field", sub = it.groupValues[1]) }
        return Kind("field", sub = "")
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

    private fun instructionsOf(part: TemplatePart): List<Ins> {
        val paras = parsePart(part.xml).paras
        val found = ArrayList<Ins>()
        for (p in paras) {
            val t = p.text.toString()
            var i = t.indexOf("<<")
            while (i >= 0) {
                val comment = t.startsWith("<</*", i)
                val commentEnd = if (comment) t.indexOf("*/>>", i) else -1
                val close = if (comment && commentEnd >= 0) commentEnd + 2 else t.indexOf(">>", i + 2)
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
            if (ins.kind in STARTS) {
                stack.add(ins)
                continue
            }
            if (ins.kind == "else") {
                val open = stack.lastOrNull()
                ins.depth = maxOf(0, stack.size - 1)
                if (open != null) open.inElse = true
                continue
            }
            if (ins.kind != "es" && ins.kind != "er") continue

            ins.depth = maxOf(0, stack.size - 1)
            ins.path = ins.path.dropLast(1)
            val open = stack.lastOrNull()
            if (open == null) continue
            val named = if (!ins.name.isNullOrEmpty() && !ins.name.startsWith("{")) ins.name else ""
            if (named.isNotEmpty() && open.name != named) {
                val deeper = stack.indexOfLast { it.name == named }
                if (deeper >= 0) {
                    while (stack.size > deeper) stack.removeAt(stack.size - 1)
                    continue
                }
            }
            stack.removeAt(stack.size - 1)
            open.end = ins
            ins.start = open
        }
        return found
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
        val kw = KEYWORD.find(b)
        if (kw != null) {
            if (kw.groupValues[1] == "es" || kw.groupValues[1] == "er") return emptyList()
            b = kw.groupValues[2]
        } else if (ELSE_START.containsMatchIn(b)) {
            b = b.substring(minOf(5, b.length))
        } else if (PREFIXED.containsMatchIn(b)) {
            b = PREFIXED.replaceFirst(b, "")
        }
        ASSIGN.find(b)?.let { b = b.substring(it.value.length) }

        val refs = ArrayList<String>()
        val m = TOKEN.matcher(b)
        var from = 0
        while (from <= b.length && m.find(from)) {
            val tok = m.group()
            from = m.end()
            if (!LEADING_LETTER.containsMatchIn(tok) && !SCOPE_START.containsMatchIn(tok)) continue
            var name = WHITESPACE.replace(tok, "")
            if (PAREN_NEXT.containsMatchIn(b.substring(from))) {
                val dot = name.lastIndexOf('.')
                if (dot < 0) continue
                name = name.substring(0, dot)
                if (SCOPE_ONLY.containsMatchIn(name)) continue
            }
            if (name.lowercase() in NOT_DATA) continue
            if (name !in refs) refs.add(name)
        }
        return refs
    }

    // ---------- API ----------

    private fun partsOf(template: Template): List<TemplatePart> = template.parts

    private fun locationOf(part: TemplatePart, ins: Ins) = NodeLocation(part.name, ins.para.n, ins.loc, ins.where)

    private val TREE_TYPE = mapOf("cs" to "condition", "cr" to "condition", "rs" to "repeat", "rr" to "repeat", "else" to "else", "comment" to "comment", "field" to "field")

    fun templateInstructions(template: Path): List<TreeNode> = templateInstructions(readTemplate(template))

    /** Every part's top-level instruction nodes in one list, the input `inferSchema` takes. */
    fun templateInstructions(template: Template): List<TreeNode> = instructionTree(template).flatMap { it.children }

    fun instructionTree(template: Path): List<PartTree> = instructionTree(readTemplate(template))

    /**
     * The instructions as a tree, one root per part. Conditions and repeats hold what is inside them as children; an
     * else node, a child of its condition, holds the else branch. Unbalanced blocks don't throw: [check] reports them.
     */
    fun instructionTree(template: Template): List<PartTree> =
        partsOf(template).map { part ->
            val found = structure(part)
            val rootChildren = ArrayList<TreeNode>()
            class Level(val ins: Ins?, var container: MutableList<TreeNode>)
            val stack = ArrayList<Level>().apply { add(Level(null, rootChildren)) }
            val nodeOf = IdentityHashMap<Ins, TreeNode>()
            for (ins in found) {
                if (ins.kind == "es" || ins.kind == "er") {
                    val open = ins.start?.let { nodeOf[it] } ?: continue
                    open.end = locationOf(part, ins)
                    val i = stack.indexOfFirst { it.ins === ins.start }
                    if (i > 0) while (stack.size > i) stack.removeAt(stack.size - 1)
                    continue
                }
                val node =
                    TreeNode(
                        TREE_TYPE.getValue(ins.kind), ins.text, dataRefs(ins.text), ArrayList(), locationOf(part, ins),
                        row = if (ins.kind == "cr" || ins.kind == "rr") true else null,
                        fieldKind = if (ins.kind == "field") ins.sub else null,
                    )
                val top = stack.last()
                if (ins.kind == "else") {
                    val block = top.ins?.let { nodeOf[it] }
                    if (block != null) {
                        block.children.add(node)
                        top.container = node.children
                        continue
                    }
                }
                top.container.add(node)
                if (ins.kind in STARTS) {
                    nodeOf[ins] = node
                    stack.add(Level(ins, node.children))
                }
            }
            PartTree(part.name, rootChildren)
        }
}
