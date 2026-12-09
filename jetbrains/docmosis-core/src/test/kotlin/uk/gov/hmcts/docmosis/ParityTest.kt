package uk.gov.hmcts.docmosis

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest

private const val CS_A = "<<cs_a>>"
private const val ES = "<<es_>>"
private const val ES_A = "<<es_a>>"
private const val WORD_DOCUMENT_XML = "word/document.xml"

/**
 * Runs the Node library and the Kotlin port over the same .docx files and compares readTemplate, templateInstructions
 * and inferSchema. The repo commits no .docx, so the corpus is the fixtures the ported tests build (packed by Node and by java.util.zip
 * implementations) plus every .docx under the directories (or files) in `PARITY_DOCX_DIRS` and every path listed in the file named by `PARITY_DOCX_LIST`. Skipped without `node`.
 */
class ParityTest {
    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private fun p(t: String) = """<w:p><w:r><w:t xml:space="preserve">${esc(t)}</w:t></w:r></w:p>"""

    private fun doc(vararg body: String) =
        """<?xml version="1.0" encoding="UTF-8"?><w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body>${body.joinToString("")}</w:body></w:document>"""

    private fun run(rpr: String, t: String) = """<w:r>$rpr<w:t xml:space="preserve">${esc(t)}</w:t></w:r>"""

    private fun tbl(vararg rows: String) = "<w:tbl>${rows.joinToString("")}</w:tbl>"

    private fun row(vararg cells: String) = "<w:tr>${cells.joinToString("") { "<w:tc>${p(it)}</w:tc>" }}</w:tr>"

    private fun t(s: String) = """<w:t xml:space="preserve">${esc(s)}</w:t>"""

    private val fixtures: Map<String, Map<String, String>> by lazy {
        val box =
            """<w:drawing><wp:inline><a:graphic><a:graphicData><wps:wsp><wps:txbx><w:txbxContent><w:p><w:pPr><w:tabs><w:tab w:val="left" w:pos="720"/></w:tabs></w:pPr><w:r>${t("<<x>>")}</w:r></w:p></w:txbxContent></wps:txbx></wps:wsp></a:graphicData></a:graphic></wp:inline></w:drawing>"""
        val bodies =
            linkedMapOf(
                "main" to mapOf(WORD_DOCUMENT_XML to DOCUMENT, "word/header1.xml" to HEADER),
                "broken" to mapOf(WORD_DOCUMENT_XML to doc(p(CS_A), p("<<cs_b>>"), p(ES_A), p("<<rs_open>>"), p("<<x"))),
                "rpr-plain" to mapOf("word/document.xml" to doc("<w:p>${run("", "<<case")}${run("""<w:rPr><w:lang w:val="en-GB"/><w:noProof/></w:rPr>""", "Ref>>")}</w:p>")),
                "rpr-bold" to mapOf("word/document.xml" to doc("<w:p>${run("", "<<case")}${run("<w:rPr><w:b/></w:rPr>", "Ref>>")}</w:p>")),
                "crossed" to mapOf(WORD_DOCUMENT_XML to doc(p(CS_A), p(CS_A), p("<<cs_b>>"), p(ES_A), p(ES_A))),
                "rows" to mapOf(WORD_DOCUMENT_XML to doc(tbl(row("<<rr_items>><<name>>", "<<price>><<er_>>")), tbl(row("<<cr_a>>", "<<cr_b>>"), row("<<er_>>", ""), row("<<er_>>", "")), tbl(row("<<cs_flag>><<a>>", ES), row("<<rs_items>>", ES)))),
                "textbox" to mapOf("word/document.xml" to doc("<w:p><w:r>${t("A")}$box${t("<<y>>")}</w:r></w:p>")),
                "tabs" to mapOf("word/document.xml" to doc("""<w:p><w:pPr><w:tabs><w:tab w:val="left" w:pos="720"/></w:tabs></w:pPr><w:r><w:t>a</w:t><w:tab/><w:t>b &amp; &#x41;&#66;</w:t></w:r></w:p>""")),
                "schema-a" to mapOf(WORD_DOCUMENT_XML to doc(*listOf("<<cs_isEngland>>", "<<claimant.name>>", "<<{dateFormat(issueDate,'d MMMM yyyy','yyyy-MM-dd')}>>", ES, "<<rs_items>>", "<<label>>", ES).map(::p).toTypedArray())),
                "schema-scopes" to mapOf(WORD_DOCUMENT_XML to doc(*listOf("<<rs_parties>>", "<<name>> <<\$root.caseRef>> <<\$parent.court.name>> <<\$this.role>>", ES).map(::p).toTypedArray())),
                "numbered-parts" to
                    mapOf(
                        WORD_DOCUMENT_XML to doc(p("<<a>>")),
                        "word/header10.xml" to doc(p("<<h10>>")),
                        "word/header2.xml" to doc(p("<<h2>>")),
                        "word/footer1.xml" to doc(p("<<f1>>")),
                    ),
            )
        bodies
    }

    private fun repoRoot(): Path? {
        var dir: Path? = Path.of("").toAbsolutePath()
        while (dir != null) {
            if (Files.exists(dir.resolve("packages/docmosis-tools/lib/docx.mjs"))) return dir
            dir = dir.parent
        }
        return null
    }

    private fun hasNode(): Boolean =
        try {
            ProcessBuilder("node", "--version").redirectErrorStream(true).start().let { it.inputStream.readAllBytes(); it.waitFor() == 0 }
        } catch (_: Exception) {
            false
        }

    private fun node(vararg args: String) {
        val process = ProcessBuilder("node", *args).redirectErrorStream(true).start()
        val output = String(process.inputStream.readAllBytes())
        check(process.waitFor() == 0) { "node ${args.toList()} failed: $output" }
    }

    private fun ref(l: NodeLocation) =
        buildJsonObject {
            put("part", l.part)
            put("paragraph", l.paragraph)
            putJsonArray("cells") { l.cells.forEach { add(buildJsonObject { put("table", it.table); put("row", it.row); put("cell", it.cell) }) } }
            put("label", l.label)
        }

    private fun treeJson(n: TreeNode): JsonObject =
        buildJsonObject {
            put("type", n.type)
            put("text", n.text)
            putJsonArray("dataRefs") { n.dataRefs.forEach { add(JsonPrimitive(it)) } }
            put("children", JsonArray(n.children.map(::treeJson)))
            put("location", ref(n.location))
            if (n.row == true) put("row", true)
            if (n.fieldKind != null) put("fieldKind", n.fieldKind)
            if (n.end != null) put("end", ref(n.end!!))
        }

    private fun sha256(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun kotlinResult(file: Path): JsonObject =
        try {
            val template = Docx.readTemplate(file)
            val tree = Docx.templateInstructions(template)
            val result = inferSchema(tree)
            buildJsonObject {
                put("file", file.toString())
                putJsonArray("parts") { template.parts.forEach { add(buildJsonObject { put("name", it.name); put("length", it.xml.length); put("sha256", sha256(it.xml)) }) } }
                put("tree", JsonArray(tree.map(::treeJson)))
                put(
                    "schema",
                    buildJsonObject {
                        put("root", result.root.toJson())
                        putJsonArray("warnings") { result.warnings.forEach { add(JsonPrimitive(it)) } }
                        putJsonArray("refs") { result.refs.forEach { r -> add(buildJsonObject { put("text", r.text); putJsonArray("paths") { r.paths.forEach { add(JsonPrimitive(it)) } } }) } }
                    },
                )
            }
        } catch (e: DocxError) {
            buildJsonObject { put("file", file.toString()); put("error", e.message) }
        } catch (_: Exception) {
            buildJsonObject { put("file", file.toString()); put("error", "internal") }
        }

    private fun firstDifference(a: JsonElement?, b: JsonElement?, at: String): String? {
        if (a is JsonObject && b is JsonObject) {
            for (key in a.keys + b.keys) firstDifference(a[key], b[key], "$at.$key")?.let { return it }
            return null
        }
        if (a is JsonArray && b is JsonArray) {
            if (a.size != b.size) return "$at: length ${a.size} vs ${b.size}"
            for (i in a.indices) firstDifference(a[i], b[i], "$at[$i]")?.let { return it }
            return null
        }
        return if (a == b) null else "$at: node=${a ?: "missing"} kotlin=${b ?: "missing"}"
    }

    private fun corpusFromEnv(): List<Path> {
        val dirs = System.getenv("PARITY_DOCX_DIRS").orEmpty().split(java.io.File.pathSeparator).filter { it.isNotBlank() }
        val out = ArrayList<Path>()
        for (d in dirs) {
            val path = Path.of(d)
            if (Files.isRegularFile(path)) {
                out.add(path)
                continue
            }
            if (!Files.isDirectory(path)) continue
            Files.walk(path).use { s ->
                s.filter {
                    val n = it.fileName.toString()
                    Files.isRegularFile(it) && n.endsWith(".docx", ignoreCase = true) && !n.startsWith("~$") && !n.startsWith(".~lock")
                }.forEach(out::add)
            }
        }
        System.getenv("PARITY_DOCX_LIST")?.takeIf { it.isNotBlank() }?.let { list -> Files.readAllLines(Path.of(list)).filter { it.isNotBlank() }.forEach { out.add(Path.of(it)) } }
        return out.sorted()
    }

    @Test
    fun `Node and Kotlin read the same instructions and infer the same schema`(@TempDir tmp: Path) {
        assumeTrue(hasNode(), "node is not on PATH")
        val root = repoRoot()
        assumeTrue(root != null, "not inside the dtsse-ide-tooling repository")
        val lib = root!!.resolve("packages/docmosis-tools/lib").toString()
        val scripts = Files.createDirectories(tmp.resolve("scripts"))
        val script = scripts.resolve("dump.mjs")
        Files.write(script, javaClass.getResourceAsStream("/parity/dump.mjs")!!.readAllBytes())

        val files = ArrayList<Path>()
        for ((name, parts) in fixtures) {
            val src = Files.createDirectories(tmp.resolve("src-$name"))
            Files.writeString(src.resolve("[Content_Types].xml"), """<?xml version="1.0"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"></Types>""")
            for ((part, xml) in parts) {
                Files.createDirectories(src.resolve(part).parent)
                Files.writeString(src.resolve(part), xml)
            }
            val packedByKotlin = tmp.resolve("kotlin-$name.docx")
            val packedByNode = tmp.resolve("node-$name.docx")
            java.util.zip.ZipOutputStream(Files.newOutputStream(packedByKotlin)).use { zip ->
                val names = listOf("[Content_Types].xml") + parts.keys
                for (entry in names) {
                    zip.putNextEntry(java.util.zip.ZipEntry(entry))
                    zip.write(Files.readAllBytes(src.resolve(entry)))
                    zip.closeEntry()
                }
            }
            node(script.toString(), "pack", lib, src.toString(), packedByNode.toString())
            files.add(packedByKotlin)
            files.add(packedByNode)
        }
        files.addAll(corpusFromEnv())

        val list = tmp.resolve("files.txt")
        Files.writeString(list, files.joinToString("\n") { it.toString() })
        val out = tmp.resolve("node.ndjson")
        node(script.toString(), "dump", lib, list.toString(), out.toString())

        val failures = ArrayList<String>()
        var withInstructions = 0
        var compared = 0
        Files.newBufferedReader(out).use { reader ->
            for (file in files) {
                val expected = Json.parseToJsonElement(reader.readLine())
                val actual = kotlinResult(file)
                firstDifference(expected, actual, file.fileName.toString())?.let(failures::add)
                if (((expected as JsonObject)["tree"] as? JsonArray)?.isNotEmpty() == true) withInstructions++
                compared++
            }
        }
        assertEquals(files.size, compared)
        println("parity: ${files.size} files (${files.size - corpusFromEnv().size} synthetic), $withInstructions with instructions, ${failures.size} differing")
        assertEquals(emptyList<String>(), failures.take(10))
    }
}
