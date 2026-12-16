package uk.gov.hmcts.builds.core

data class Team(
    val product: String,
    val label: String,
    val repos: List<RepoEntry>,
    val view: JenkinsViewWithJobs? = null,
)

/** One team per workspace product, sorted by display name. */
fun buildTeams(
    repos: List<RepoEntry>,
    views: List<JenkinsViewWithJobs>,
    overrides: Map<String, String> = emptyMap(),
): List<Team> =
    listProducts(repos)
        .map { product ->
            val view = matchView(product.name, views, overrides)
            Team(product.name, view?.name ?: product.name, product.repos, view)
        }
        .sortedWith { a, b -> a.label.compareTo(b.label, ignoreCase = true) }
