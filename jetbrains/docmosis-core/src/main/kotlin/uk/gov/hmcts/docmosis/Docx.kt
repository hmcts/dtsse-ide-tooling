package uk.gov.hmcts.docmosis

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.IdentityHashMap
import java.util.regex.Pattern

class DocxError(message: String, val exitCode: Int = 2, val details: List<String>? = null) : Exception(message)

data class TemplatePart(val name: String, val xml: String)

/** The document, header and footer parts of a template, document first. [path] is empty for a template built in memory. */
data class Template(val path: String = "", val parts: List<TemplatePart>)

data class Problem(val level: String, val part: String, val loc: String?, val msg: String)

data class CheckResult(val instructions: Int, val errors: Int, val warnings: Int, val problems: List<Problem>)

data class Located(val text: String, val part: String, val path: List<String>, val loc: String)

data class MovedPair(val from: Located, val to: Located)

data class DiffResult(
    val added: List<Located>,
    val removed: List<Located>,
    val moved: List<MovedPair>,
    val oldCount: Int,
    val newCount: Int,
)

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

data class TextLine(val kind: String, val loc: String, val text: String)

data class PartText(val part: String, val lines: List<TextLine>)

/** One instruction in document order. [name] is set for block tags and else; [fieldKind] for fields. */
data class FieldEntry(
    val part: String,
    val loc: String,
    val location: NodeLocation,
    val depth: Int,
    val text: String,
    val kind: String,
    val fieldKind: String?,
    val name: String?,
    val dataRefs: List<String>,
)

data class PackResult(val dir: String, val file: String, val skipped: List<String>)

object Docx {
    const val ELSE_MARK = "\u0001"

    private const val WS = """\t\n\u000b\f\r \u00a0\u1680\u2000-\u200a\u2028\u2029\u202f\u205f\u3000\ufeff"""
    private const val S = "[$WS]"
    private const val NS = "[^$WS]"
    private const val DOLLAR = "\\$"
    private const val SEGMENT = "[A-Za-z_]\\w*"
    private const val STEP = "(?:$S*\\.$S*$SEGMENT|$S*\\[$S*\\d+$S*\\])"
    private const val NAME = "(?:$DOLLAR(?:root|parent|this)$STEP+|$SEGMENT$STEP*)"
    private const val BLOCK_TAG = "(?:w:tbl|/w:tbl|w:tr|w:tc|w:p|w:sectPr)"

    private val CONTENT_PART = Regex("^word/(document|header\\d*|footer\\d*)\\.xml\\z")
    private val BREAK_BEFORE = Regex("(?=<$BLOCK_TAG[$WS>/])")
    private val UNBREAK = Regex("\\r?\\n[ \\t]*(?=<$BLOCK_TAG[$WS>/])")
    private const val ORDER_FILE = ".docx-entries"
    private const val ORIGINAL_DIR = ".docx-original"

    private fun isJsSpace(c: Char): Boolean =
        c == '\t' || c == '\n' || c == '\u000b' || c == '\u000c' || c == '\r' || c == ' ' || c == '\u00a0' || c == '\u1680' ||
            c in '\u2000'..'\u200a' || c == '\u2028' || c == '\u2029' || c == '\u202f' || c == '\u205f' || c == '\u3000' || c == '\ufeff'

    private fun jsTrim(s: String): String = s.trim(::isJsSpace)

    private fun jsStringify(s: String): String {
        val sb = StringBuilder("\"")
        for ((i, c) in s.withIndex()) {
            when {
                c == '"' -> sb.append("\\\"")
                c == '\\' -> sb.append("\\\\")
                c == '\b' -> sb.append("\\b")
                c == '\u000c' -> sb.append("\\f")
                c == '\n' -> sb.append("\\n")
                c == '\r' -> sb.append("\\r")
                c == '\t' -> sb.append("\\t")
                c.code < 0x20 -> sb.append("\\u%04x".format(c.code))
                Character.isHighSurrogate(c) && !(i + 1 < s.length && Character.isLowSurrogate(s[i + 1])) -> sb.append("\\u%04x".format(c.code))
                Character.isLowSurrogate(c) && !(i > 0 && Character.isHighSurrogate(s[i - 1])) -> sb.append("\\u%04x".format(c.code))
                else -> sb.append(c)
            }
        }
        return sb.append('"').toString()
    }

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

    private val RPR_NOISE = Regex("<w:(lang|noProof|proofErr)\\b[^>]*/>")
    private val RPR_RSID = Regex("$S+w:rsid\\w*=\"[^\"]*\"")
    private val RPR_EMPTY = Regex("^<w:rPr\\b[^>]*>$S*</w:rPr>\\z")

    /** rPr differences that don't change how text looks or how Docmosis reads it. An rPr left with no children is the same as none. */
    private fun normaliseRpr(rpr: String): String {
        val r = rpr.replace(RPR_NOISE, "").replace(RPR_RSID, "")
        return if (RPR_EMPTY.containsMatchIn(r)) "" else r
    }

    private class Run(val n: Int) {
        var rpr = ""
    }

    private class Marker(val at: Int, val what: String)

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
        val markers = ArrayList<Marker>()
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
        var rprStart = -1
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
                    "w:rPr" ->
                        if (run != null && rprStart >= 0) {
                            run.rpr = normaliseRpr(xml.substring(rprStart, tokEnd))
                            rprStart = -1
                        }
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
                "w:rPr" -> if (run != null && !selfClose) rprStart = index
                "w:t" -> if (!selfClose) inText = true
                "w:tabs" -> if (!selfClose) tabsDepth += 1
                "w:tab" -> if (run != null && para != null && tabsDepth == 0) para.addText("\t", run, index)
                "w:br", "w:cr" -> if (run != null && para != null) para.addText("\n", run, index)
                "w:noBreakHyphen" -> if (run != null && para != null) para.addText("-", run, index)
                "w:bookmarkStart", "w:bookmarkEnd", "w:proofErr", "w:fldChar", "w:fldSimple", "w:hyperlink", "w:ins", "w:del", "w:smartTag", "w:sdt" ->
                    para?.markers?.add(Marker(para.text.length, name.substring(2)))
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
    private val ENDS_FOR = mapOf("es" to setOf("cs", "rs"), "er" to setOf("cr", "rr"))
    private val END_FOR = mapOf("cs" to "es_", "rs" to "es_", "cr" to "er_", "rr" to "er_")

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
        val runs: Int,
        val mixedFormat: Boolean,
        var interrupts: List<String>,
    ) {
        var path: List<String> = emptyList()
        var depth = 0
        var inElse = false
        var start: Ins? = null
        var end: Ins? = null
    }

    private class Found(val found: List<Ins>, val problems: MutableList<Problem>)

    private fun instructionsOf(part: TemplatePart): Found {
        val paras = parsePart(part.xml).paras
        val found = ArrayList<Ins>()
        val problems = ArrayList<Problem>()
        for (p in paras) {
            val t = p.text.toString()
            var i = t.indexOf("<<")
            while (i >= 0) {
                val comment = t.startsWith("<</*", i)
                val commentEnd = if (comment) t.indexOf("*/>>", i) else -1
                val close = if (comment && commentEnd >= 0) commentEnd + 2 else t.indexOf(">>", i + 2)
                val next = t.indexOf("<<", i + 2)
                if (close < 0 || (next in 0 until close && !comment)) {
                    problems.add(Problem("error", part.name, locate(p), "\"<<\" with no closing \">>\" in the same paragraph: ${jsStringify(t.substring(i, minOf(t.length, i + 40)))}"))
                    i = next
                    continue
                }
                val end = close + 2
                val body = t.substring(i + 2, close)
                val runs = HashSet<Int>()
                val rprs = HashSet<String>()
                for (k in i until minOf(end, p.chars.size)) {
                    runs.add(p.chars[k].n)
                    rprs.add(p.chars[k].rpr)
                }
                val interrupts = p.markers.filter { it.at > i && it.at < end }.map { it.what }.distinct()
                val cls = classify(body)
                found.add(Ins(part.name, p, p.offsets[i], locate(p), p.where, body, cls.kind, cls.name, cls.sub, runs.size, rprs.size > 1, interrupts))
                i = t.indexOf("<<", end)
            }
        }
        // Paragraphs are listed as they open, so a text box's paragraph comes after the text of the paragraph around it; the XML offset puts instructions back in document order.
        return Found(found.sortedBy { it.at }, problems)
    }

    /** Pairs starts with ends. Returns the instructions with depth and block links, plus problems. */
    private fun structure(part: TemplatePart): Found {
        val result = instructionsOf(part)
        val found = result.found
        val problems = result.problems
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
                if (open == null) {
                    problems.add(Problem("error", part.name, ins.loc, "<<${ins.text}>> is not inside a block"))
                } else if (open.kind != "cs" && open.kind != "cr") {
                    problems.add(Problem("warning", part.name, ins.loc, "<<${ins.text}>> is inside <<${open.text}>> (${open.loc}), not a cs_ or cr_ block; check the <<es_>> isn't missing before it"))
                }
                continue
            }
            if (ins.kind != "es" && ins.kind != "er") continue

            ins.depth = maxOf(0, stack.size - 1)
            ins.path = ins.path.dropLast(1)
            val open = stack.lastOrNull()
            if (open == null) {
                problems.add(Problem("error", part.name, ins.loc, "<<${ins.text}>> closes nothing"))
                continue
            }
            val named = if (!ins.name.isNullOrEmpty() && !ins.name.startsWith("{")) ins.name else ""
            if (named.isNotEmpty() && open.name != named) {
                val deeper = stack.indexOfLast { it.name == named }
                if (deeper >= 0) {
                    problems.add(Problem("error", part.name, ins.loc, "<<${ins.text}>> closes <<${stack[deeper].text}>> (${stack[deeper].loc}) while <<${open.text}>> (${open.loc}) is still open: the blocks cross"))
                    while (stack.size > deeper) stack.removeAt(stack.size - 1)
                    continue
                }
                problems.add(Problem("warning", part.name, ins.loc, "<<${ins.text}>> is named differently from the block it closes, <<${open.text}>> (${open.loc})"))
            }
            if (ENDS_FOR.getValue(ins.kind).contains(open.kind).not()) {
                problems.add(Problem("error", part.name, ins.loc, "<<${ins.text}>> closes <<${open.text}>> (${open.loc}), which ends with <<${END_FOR[open.kind]}>>"))
            }
            stack.removeAt(stack.size - 1)
            open.end = ins
            ins.start = open
        }
        for (open in stack) {
            problems.add(Problem("error", part.name, open.loc, "<<${open.text}>> is never closed (expected <<${END_FOR[open.kind]}>>)"))
        }
        return Found(found, problems)
    }

    private fun sameCell(a: CellRef, b: CellRef) = a.table == b.table && a.row == b.row && a.cell == b.cell

    /**
     * A block normally wraps whole tables, whole rows, or content inside one cell. Docmosis renders blocks that cross a
     * table edge, but what it keeps or repeats is hard to predict, so those are warnings. A cs_ or rs_ whose ends are in
     * different cells of one row it rejects. Row blocks are checked by [rowTagProblems].
     */
    private fun layoutProblems(part: TemplatePart, found: List<Ins>): List<Problem> {
        val out = ArrayList<Problem>()
        for (s in found) {
            val e = s.end ?: continue
            val a = s.where
            val b = e.where
            val label = "<<${s.text}>> (${s.loc}) … <<${e.text}>> (${e.loc})"
            var common = 0
            while (common < a.size && common < b.size && a[common].table == b[common].table) common++
            if (common < a.size && common < b.size) {
                out.add(Problem("warning", part.name, s.loc, "$label start and end in different tables"))
                continue
            }
            if (a.size != b.size) {
                out.add(Problem("warning", part.name, s.loc, "$label: one end is inside a table and the other isn't"))
                continue
            }
            if (a.isEmpty()) {
                if (s.kind == "rr" || s.kind == "cr") {
                    out.add(Problem("error", part.name, s.loc, "$label: ${s.kind}_ is a table-row instruction but isn't in a table"))
                }
                continue
            }
            val ia = a.last()
            val ib = b.last()
            if (sameCell(ia, ib) || s.kind == "rr" || s.kind == "cr") continue
            if (ia.row == ib.row) {
                out.add(Problem("error", part.name, s.loc, "$label start and end in different cells of the same row, which Docmosis rejects as unmatched; keep both in one cell, or use ${if (s.kind == "cs") "cr_" else "rr_"} rows"))
                continue
            }
            out.add(Problem("info", part.name, s.loc, "$label spans rows ${ia.row}-${ib.row} of one table; check the rendered rows"))
        }
        return out
    }

    /**
     * Docmosis rejects a table row holding more than one rr_, cr_ or er_, so a row block's start and end are always in
     * different rows: the block is its first row to its last.
     */
    private fun rowTagProblems(part: TemplatePart, found: List<Ins>): List<Problem> {
        val out = ArrayList<Problem>()
        val seen = HashMap<String, Ins>()
        for (ins in found) {
            if ((ins.kind != "rr" && ins.kind != "cr" && ins.kind != "er") || ins.where.isEmpty()) continue
            val key = ins.where.joinToString(">") { "${it.table}.${it.row}" }
            val first = seen[key]
            if (first == null) {
                seen[key] = ins
                continue
            }
            val one = if (ins.start === first) " A ${first.kind}_ block needs at least two rows: <<${first.text}>> in its first row and <<${ins.text}>> in its last." else ""
            out.add(Problem("error", part.name, ins.loc, "<<${ins.text}>> is in the same table row as <<${first.text}>> (${first.loc}), and Docmosis allows one rr_, cr_ or er_ per row.$one"))
        }
        return out
    }

    private fun splitProblems(part: TemplatePart, found: List<Ins>): List<Problem> {
        val out = ArrayList<Problem>()
        for (ins in found) {
            ins.interrupts = ins.interrupts.filter { it != "proofErr" }
            if (ins.interrupts.isNotEmpty()) {
                out.add(Problem("warning", part.name, ins.loc, "<<${ins.text}>> has ${ins.interrupts.joinToString(", ")} inside it"))
            } else if (ins.runs > 1 && ins.mixedFormat) {
                out.add(Problem("warning", part.name, ins.loc, "<<${ins.text}>> is split across ${ins.runs} runs with different formatting"))
            }
        }
        val plain = found.count { it.runs > 1 && !it.mixedFormat && it.interrupts.isEmpty() }
        if (plain > 0) {
            out.add(Problem("info", part.name, "", "$plain instruction(s) split across runs with the same formatting, which Docmosis joins"))
        }
        return out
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

    fun text(template: Path): List<PartText> = text(readTemplate(template))

    /** The template's text by part: one entry per top-level paragraph, and one per table row with its cells joined by " | " (paragraphs within a cell by " ¶ "). */
    fun text(template: Template): List<PartText> {
        fun flat(s: String) = s.replace("\n", " ⏎ ")
        lateinit var blockText: (Block) -> String
        fun cellText(c: Cell) = c.children.map(blockText).filter { it.isNotEmpty() }.joinToString(" ¶ ")
        fun rowText(r: Row) = r.cells.joinToString(" | ") { cellText(it) }
        blockText = { b ->
            when (b) {
                is Para -> flat(b.text.toString())
                is Table -> "[${b.rows.joinToString(" ¶ ") { rowText(it) }}]"
            }
        }
        return partsOf(template).map { part ->
            val lines = ArrayList<TextLine>()
            for (b in parsePart(part.xml).root.children) {
                when (b) {
                    is Para -> lines.add(TextLine("para", "p${b.n}", flat(b.text.toString())))
                    is Table -> for (r in b.rows) lines.add(TextLine("row", "t${b.n}.r${r.n}", rowText(r)))
                }
            }
            PartText(part.name, lines)
        }
    }

    fun fields(template: Path): List<FieldEntry> = fields(readTemplate(template))

    /** Every instruction in document order, with its block depth. Kind: cs, cr, rs, rr, es, er, else, comment or field. */
    fun fields(template: Template): List<FieldEntry> {
        val out = ArrayList<FieldEntry>()
        for (part in partsOf(template)) {
            for (ins in structure(part).found) {
                out.add(
                    FieldEntry(
                        part.name, ins.loc, locationOf(part, ins), ins.depth, ins.text, ins.kind,
                        if (ins.kind == "field") ins.sub else null, ins.name, dataRefs(ins.text),
                    ),
                )
            }
        }
        return out
    }

    private val TREE_TYPE = mapOf("cs" to "condition", "cr" to "condition", "rs" to "repeat", "rr" to "repeat", "else" to "else", "comment" to "comment", "field" to "field")

    fun templateSchema(template: Path): InferResult = templateSchema(readTemplate(template))

    /** The data a template expects, inferred from every part's instructions; `refs` is left empty. */
    fun templateSchema(template: Template): InferResult = inferSchema(templateInstructions(template), refs = false)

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
            val found = structure(part).found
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

    fun check(template: Path): CheckResult = check(readTemplate(template))

    /** Problems Docmosis rejects or mis-renders, errors first. */
    fun check(template: Template): CheckResult {
        val problems = ArrayList<Problem>()
        var instructions = 0
        for (part in partsOf(template)) {
            val s = structure(part)
            instructions += s.found.size
            problems.addAll(s.problems)
            problems.addAll(layoutProblems(part, s.found))
            problems.addAll(rowTagProblems(part, s.found))
            problems.addAll(splitProblems(part, s.found))
        }
        val rank = mapOf("error" to 0, "warning" to 1, "info" to 2)
        val sorted = problems.sortedBy { rank.getValue(it.level) }
        return CheckResult(instructions, sorted.count { it.level == "error" }, sorted.count { it.level == "warning" }, sorted)
    }

    private class Item(val key: String, val located: Located)

    private fun flatten(template: Template): List<Item> {
        val items = ArrayList<Item>()
        for (part in partsOf(template)) {
            for (ins in structure(part).found.filter { it.kind != "es" && it.kind != "er" }) {
                items.add(Item("${part.name}\u0000${ins.path.joinToString("\u0000")}\u0000${ins.text}", Located(ins.text, part.name, ins.path, ins.loc)))
            }
        }
        return items
    }

    private fun lcsMatch(a: List<Item>, b: List<Item>): Pair<Set<Int>, Set<Int>> {
        val n = a.size
        val m = b.size
        val dp = Array(n + 1) { ShortArray(m + 1) }
        fun at(i: Int, j: Int) = dp[i][j].toInt() and 0xffff
        for (i in n - 1 downTo 0) {
            for (j in m - 1 downTo 0) {
                dp[i][j] = (if (a[i].key == b[j].key) at(i + 1, j + 1) + 1 else maxOf(at(i + 1, j), at(i, j + 1))).toShort()
            }
        }
        val inA = HashSet<Int>()
        val inB = HashSet<Int>()
        var i = 0
        var j = 0
        while (i < n && j < m) {
            if (a[i].key == b[j].key) {
                inA.add(i++)
                inB.add(j++)
            } else if (at(i + 1, j) >= at(i, j + 1)) {
                i++
            } else {
                j++
            }
        }
        return inA to inB
    }

    fun diff(oldTemplate: Path, newTemplate: Path): DiffResult = diff(readTemplate(oldTemplate), readTemplate(newTemplate))

    /**
     * Instructions added, removed and moved between two templates, matched in order by text and enclosing blocks; es_
     * and er_ are left out. Each item's path lists its enclosing blocks, and a block entry ending in [ELSE_MARK] means
     * its else branch.
     */
    fun diff(oldTemplate: Template, newTemplate: Template): DiffResult {
        val a = flatten(oldTemplate)
        val b = flatten(newTemplate)
        val (inA, inB) = lcsMatch(a, b)
        val removed = a.filterIndexed { i, _ -> i !in inA }.map { it.located }.toMutableList()
        val added = b.filterIndexed { i, _ -> i !in inB }.map { it.located }.toMutableList()
        val moved = ArrayList<MovedPair>()
        for (r in removed.toList()) {
            val k = added.indexOfFirst { it.text == r.text && it.part == r.part }
            if (k >= 0) {
                moved.add(MovedPair(r, added[k]))
                added.removeAt(k)
                removed.removeAt(removed.indexOfFirst { it === r })
            }
        }
        return DiffResult(added, removed, moved, a.size, b.size)
    }

    // ---------- pack and unpack ----------

    private val UNSAFE_ENTRY = Regex("^[\\\\/]|^[A-Za-z]:|\\\\|(^|/)\\.\\.(/|\\z)")

    /** Extracts a .docx for editing: content parts get a line break before each table, row, cell and paragraph. */
    fun unpack(file: Path, dir: Path) {
        if (!Files.exists(file) || Files.isDirectory(file)) throw DocxError("unpack needs a .docx file: $file")
        if (Files.exists(dir) && Files.list(dir).use { it.findAny().isPresent }) throw DocxError("$dir exists and isn't empty")
        val entries = Zip.open(file)
        for (e in entries) {
            if (UNSAFE_ENTRY.containsMatchIn(e.name)) throw DocxError("$file has an entry outside its folder: ${e.name}")
        }
        Files.createDirectories(dir)
        Files.writeString(dir.resolve(ORDER_FILE), entries.joinToString("\n") { it.name } + "\n")
        for (e in entries) {
            val f = dir.resolve(e.name)
            val data = e.read()
            Files.createDirectories(f.parent)
            val time = Zip.toFileTime(e.mtime)
            if (CONTENT_PART.containsMatchIn(e.name)) {
                val keep = dir.resolve(ORIGINAL_DIR).resolve(e.name)
                Files.createDirectories(keep.parent)
                Files.write(keep, data)
                Files.setLastModifiedTime(keep, time)
                Files.write(f, BREAK_BEFORE.replace(String(data, StandardCharsets.UTF_8), "\n").toByteArray(StandardCharsets.UTF_8))
            } else {
                Files.write(f, data)
            }
            Files.setLastModifiedTime(f, time)
        }
    }

    private val PART_DIRS = setOf("word", "customXml", "docProps", "_rels")
    private val JUNK_SUFFIX = Regex("(~|\\.swp|\\.swo)\\z")
    private val JUNK_NAME = Regex("(^|/)(Thumbs\\.db|desktop\\.ini)\\z", RegexOption.IGNORE_CASE)

    private fun isJunk(name: String): Boolean {
        val segments = name.split("/")
        return segments.withIndex().any { (i, s) -> s.startsWith(".") && !(s == ".rels" && i > 0 && segments[i - 1] == "_rels") } ||
            JUNK_SUFFIX.containsMatchIn(name) || JUNK_NAME.containsMatchIn(name)
    }

    private class Entries(val saved: List<String>, val include: List<String>, val skipped: List<String>)

    /**
     * The files pack zips: every entry unpack recorded in the order file that is still there, and new files under the
     * folders a .docx keeps its parts in. Editor backups, swap files, dotfiles (but not _rels/.rels) and anything else
     * are skipped and returned, so the caller can say so.
     */
    private fun packEntries(dir: Path): Entries {
        val orderFile = dir.resolve(ORDER_FILE)
        val saved = if (Files.exists(orderFile)) Files.readString(orderFile).split("\n").filter { it.isNotEmpty() } else emptyList()
        val recorded = saved.toSet()
        val include = ArrayList<String>()
        val skipped = ArrayList<String>()
        for (n in walkDir(dir)) {
            val ok = n in recorded || n == "[Content_Types].xml" || (n.substringBefore('/') in PART_DIRS && n.contains('/') && !isJunk(n))
            (if (ok) include else skipped).add(n)
        }
        return Entries(saved, include, skipped)
    }

    /** Entries go in the original file's order, so an unchanged folder packs back to the same bytes. New parts follow, and [Content_Types].xml is always first, as Word writes it. */
    private fun packOrder(saved: List<String>, names: List<String>): List<String> {
        val present = names.toSet()
        val known = saved.filter { it in present }
        val knownSet = known.toSet()
        fun rank(n: String) = if (n.startsWith("_rels/")) 1 else if (n.startsWith("docProps/")) 2 else 3
        val extra = names.filter { it !in knownSet }.sortedWith { x, y -> rank(x).compareTo(rank(y)).takeIf { it != 0 } ?: x.compareTo(y) }
        val all = known + extra
        return listOf("[Content_Types].xml") + all.filter { it != "[Content_Types].xml" }
    }

    /** Undoes unpack's line breaks. A part whose content is unchanged gets its original bytes back, including any line breaks the original file had. */
    private fun contentPart(dir: Path, name: String): ByteArray {
        val edited = UNBREAK.replace(String(Files.readAllBytes(dir.resolve(name)), StandardCharsets.UTF_8), "")
        val keep = dir.resolve(ORIGINAL_DIR).resolve(name)
        if (Files.exists(keep)) {
            val original = Files.readAllBytes(keep)
            if (UNBREAK.replace(String(original, StandardCharsets.UTF_8), "") == edited) return original
        }
        return edited.toByteArray(StandardCharsets.UTF_8)
    }

    /**
     * Zips a folder back into a .docx. The .docx is zipped beside the target and checked before it replaces it, so on
     * broken XML the target is untouched and this throws with exitCode 1 and details listing the problems.
     */
    fun pack(dir: Path, file: Path): PackResult {
        if (!Files.isDirectory(dir)) throw DocxError("pack needs a folder: $dir")
        val entries = packEntries(dir)
        val names = entries.include
        if ("[Content_Types].xml" !in names) throw DocxError("$dir has no [Content_Types].xml")
        if ("word/document.xml" !in names) throw DocxError("$dir has no word/document.xml")

        val files =
            packOrder(entries.saved, names).map { name ->
                val src = dir.resolve(name)
                val data = if (CONTENT_PART.containsMatchIn(name)) contentPart(dir, name) else Files.readAllBytes(src)
                ZipFile(name, data, Zip.toLocal(Files.getLastModifiedTime(src)))
            }
        val errors = ArrayList<String>()
        for (f in files.filter { it.name.endsWith(".xml") || it.name.endsWith(".rels") }) {
            xmlProblem(String(f.data, StandardCharsets.UTF_8))?.let { errors.add("${f.name}: $it") }
        }
        if (errors.isNotEmpty()) {
            throw DocxError("the XML is broken, so $file was not written:\n  ${errors.joinToString("\n  ")}", exitCode = 1, details = errors)
        }
        val out = file.toAbsolutePath().normalize()
        val tmp = out.resolveSibling(".${out.fileName}.${ProcessHandle.current().pid()}-${System.currentTimeMillis()}.tmp")
        try {
            Files.write(tmp, Zip.build(files))
            Files.move(tmp, out, StandardCopyOption.REPLACE_EXISTING)
            return PackResult(dir.toString(), file.toString(), entries.skipped)
        } finally {
            Files.deleteIfExists(tmp)
        }
    }

    // ---------- XML check ----------

    private val ENTITY = Pattern.compile("&(?:amp|lt|gt|quot|apos|#[0-9]+|#x[0-9a-fA-F]+);")

    private class XmlToken(val index: Int, val end: Int, val close: String, val name: String?, val attrs: String, val selfClose: Boolean)

    private fun nextXmlToken(xml: String, from: Int): XmlToken? {
        var i = xml.indexOf('<', from)
        while (i >= 0) {
            if (xml.startsWith("<!--", i)) {
                val e = xml.indexOf("-->", i + 4)
                if (e >= 0) return XmlToken(i, e + 3, "", null, "", false)
            } else if (xml.startsWith("<?", i)) {
                val e = xml.indexOf("?>", i + 2)
                if (e >= 0) return XmlToken(i, e + 2, "", null, "", false)
            } else if (xml.startsWith("<![CDATA[", i)) {
                val e = xml.indexOf("]]>", i + 9)
                if (e >= 0) return XmlToken(i, e + 3, "", null, "", false)
            }
            val tag = tagAt(xml, i) { it in 'A'..'Z' || it in 'a'..'z' || it == '_' || it == ':' }
            if (tag != null) {
                return XmlToken(i, tag.end, if (tag.close) "/" else "", tag.name, xml.substring(tag.attrsStart, tag.attrsEnd), tag.selfClose)
            }
            i = xml.indexOf('<', i + 1)
        }
        return null
    }

    private fun badAmp(s: String, at: Int): String? {
        var i = s.indexOf('&')
        while (i >= 0) {
            if (!ENTITY.matcher(s).region(i, s.length).lookingAt()) return "\"&\" at offset ${at + i} isn't an entity; write &amp;"
            i = s.indexOf('&', i + 1)
        }
        return null
    }

    /** The first problem in an XML part an edit is likely to cause: a tag closed out of order or never closed, an & that doesn't start an entity, or a < that doesn't start markup. */
    fun xmlProblem(xml: String): String? {
        val stack = ArrayList<String>()
        var last = 0
        while (true) {
            val m = nextXmlToken(xml, last) ?: break
            val between = xml.substring(last, m.index)
            val lt = between.indexOf('<')
            if (lt >= 0) return "\"<\" at offset ${last + lt} doesn't start a tag; write &lt;"
            badAmp(between, last)?.let { return it }
            last = m.end
            val name = m.name ?: continue
            if (m.attrs.contains('<')) return "\"<\" inside <$name> at offset ${m.index}; write &lt;"
            badAmp(m.attrs, m.index + 1 + m.close.length + name.length)?.let { return it }
            if (m.selfClose) continue
            if (m.close.isEmpty()) {
                stack.add(name)
            } else if ((if (stack.isEmpty()) null else stack.removeAt(stack.size - 1)) != name) {
                return "</$name> at offset ${m.index} doesn't close the open element"
            }
        }
        val rest = xml.substring(last)
        if (rest.contains('<')) return "\"<\" at offset ${last + rest.indexOf('<')} doesn't start a tag; write &lt;"
        badAmp(rest, last)?.let { return it }
        if (stack.isNotEmpty()) return "<${stack.last()}> is never closed"
        return null
    }
}
