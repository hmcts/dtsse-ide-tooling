package uk.gov.hmcts.builds.core

data class Product(val name: String, val repos: List<RepoEntry>)

interface JenkinsView {
    val name: String
    val url: String
}

data class ViewRef(override val name: String, override val url: String) : JenkinsView

fun listProducts(repos: List<RepoEntry>): List<Product> {
    val byName = LinkedHashMap<String, MutableList<RepoEntry>>()
    for (repo in repos) {
        val product = repo.product ?: continue
        byName.getOrPut(product) { ArrayList() }.add(repo)
    }
    return byName.map { (name, list) -> Product(name, list) }.sortedWith { a, b -> a.name.compareTo(b.name) }
}

fun <V : JenkinsView> matchView(product: String, views: List<V>, overrides: Map<String, String> = emptyMap()): V? {
    val wanted = (overrides[product] ?: product).lowercase()
    return views.find { it.name.lowercase() == wanted }
}

/** The repo whose clone contains [relativePath], a path relative to the workspace root. */
fun repoForPath(repos: List<RepoEntry>, relativePath: String): RepoEntry? {
    val normalised = relativePath.replace('\\', '/')
    return repos.find { normalised == it.path || normalised.startsWith("${it.path}/") }
}
