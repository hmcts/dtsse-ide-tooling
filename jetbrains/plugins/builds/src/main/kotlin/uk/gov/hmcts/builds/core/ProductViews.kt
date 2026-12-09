package uk.gov.hmcts.builds.core

/** One `product=View name` per line; blank lines and lines without both sides are ignored. */
fun parseProductViews(text: String): Map<String, String> {
    val views = LinkedHashMap<String, String>()
    for (line in text.lines()) {
        val eq = line.indexOf('=')
        if (eq <= 0) continue
        val product = line.substring(0, eq).trim()
        val view = line.substring(eq + 1).trim()
        if (product.isNotEmpty() && view.isNotEmpty()) views[product] = view
    }
    return views
}

fun formatProductViews(views: Map<String, String>): String = views.entries.joinToString("\n") { (product, view) -> "$product=$view" }
