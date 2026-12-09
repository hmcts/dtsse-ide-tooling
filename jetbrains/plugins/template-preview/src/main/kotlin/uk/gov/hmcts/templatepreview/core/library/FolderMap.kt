package uk.gov.hmcts.templatepreview.core.library

import java.math.BigInteger
import java.text.Collator
import java.util.Locale

data class FolderContents(
    /** Child folders, as paths relative to the library's folder. */
    val folders: List<String>,
    val files: List<Template>,
)

private val collator: Collator = Collator.getInstance(Locale.ROOT).apply { strength = Collator.PRIMARY }
private val CHUNK = Regex("\\d+|\\D+")

/** Compares names ignoring case and accents, with runs of digits compared as numbers, as `Intl.Collator` does with `numeric`. */
fun naturalCompare(a: String, b: String): Int {
    val left = CHUNK.findAll(a).map { it.value }.toList()
    val right = CHUNK.findAll(b).map { it.value }.toList()
    for (i in 0 until minOf(left.size, right.size)) {
        val x = left[i]
        val y = right[i]
        val result =
            if (x[0].isDigit() && y[0].isDigit()) BigInteger(x).compareTo(BigInteger(y)) else collator.compare(x, y)
        if (result != 0) return result
    }
    return left.size.compareTo(right.size)
}

fun baseName(file: String): String = file.substring(file.lastIndexOf('/') + 1)

fun relativeTo(prefix: String, file: String): String = if (prefix.isNotEmpty() && file.startsWith("$prefix/")) file.substring(prefix.length + 1) else file

fun dirName(file: String): String = if ('/' in file) file.substring(0, file.lastIndexOf('/')) else ""

/** A library's templates grouped by folder, built in one pass and sorted per folder on first use. */
class FolderMap(templates: List<Template>, val prefix: String) {
    private class Entry {
        val folders = LinkedHashSet<String>()
        val files = ArrayList<Template>()
        var sorted: FolderContents? = null
    }

    private val folders = HashMap<String, Entry>()

    init {
        entry("")
        for (template in templates) {
            var folder = dirName(relativeTo(prefix, template.path))
            entry(folder).files.add(template)
            while (folder != "") {
                val parent = dirName(folder)
                val siblings = entry(parent).folders
                if (folder in siblings) break
                siblings.add(folder)
                folder = parent
            }
        }
    }

    fun children(folder: String): FolderContents {
        val entry = folders[folder] ?: return FolderContents(emptyList(), emptyList())
        return entry.sorted
            ?: FolderContents(
                entry.folders.sortedWith { a, b -> naturalCompare(baseName(a), baseName(b)) },
                entry.files.sortedWith { a, b -> naturalCompare(baseName(a.path), baseName(b.path)) },
            ).also { entry.sorted = it }
    }

    private fun entry(folder: String): Entry = folders.getOrPut(folder) { Entry() }
}

data class SearchItem(val label: String, val description: String, val library: LibraryConfig, val template: Template)

class LibraryListing(val library: LibraryConfig, val templates: List<Template>)

/** One row per template; the description names the folder, and the library when there are several. */
fun searchItems(listings: List<LibraryListing>): List<SearchItem> {
    val several = listings.size > 1
    val items = ArrayList<SearchItem>()
    for ((library, templates) in listings.map { it.library to it.templates }) {
        for (template in templates) {
            val folder = dirName(relativeTo(library.path, template.path))
            val description = if (several) (if (folder.isNotEmpty()) "${library.label} · $folder" else library.label) else folder
            items.add(SearchItem(baseName(template.path), description, library, template))
        }
    }
    return items.sortedWith { a, b ->
        naturalCompare(a.label, b.label).takeIf { it != 0 } ?: naturalCompare(a.description, b.description)
    }
}

fun formatSize(bytes: Long): String =
    when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "${Math.round(bytes / 1024.0)} KB"
        else -> "%.1f MB".format(Locale.ROOT, bytes / (1024.0 * 1024.0))
    }
