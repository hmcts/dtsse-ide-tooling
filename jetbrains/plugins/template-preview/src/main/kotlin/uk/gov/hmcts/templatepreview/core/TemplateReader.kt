package uk.gov.hmcts.templatepreview.core

import uk.gov.hmcts.docmosis.Docx
import uk.gov.hmcts.docmosis.InstructionNode
import java.nio.file.Files
import java.nio.file.Path

/** The only code that reads a .docx, through the docmosis template library, so the plugin and the CLI agree on what a template contains. */
fun readInstructionTree(docx: Path): List<InstructionNode> = Docx.templateInstructions(Docx.readTemplate(docx))

/**
 * Reads one template's instruction tree, re-reading only when the file's size, mtime or file key has changed.
 * [read] returns the same list while the file is unchanged, so callers can skip work by comparing identity.
 */
class CachedTemplateReader(
    private val docx: Path,
    private val readTree: (Path) -> List<InstructionNode> = ::readInstructionTree,
) {
    private var cached: Pair<String, List<InstructionNode>>? = null

    @Synchronized
    fun read(): List<InstructionNode> {
        val attributes = Files.readAttributes(docx, java.nio.file.attribute.BasicFileAttributes::class.java)
        val key = "${attributes.size()}\u0000${attributes.lastModifiedTime().toMillis()}\u0000${attributes.fileKey()}"
        cached?.takeIf { it.first == key }?.let { return it.second }
        val tree = readTree(docx)
        cached = key to tree
        return tree
    }
}
