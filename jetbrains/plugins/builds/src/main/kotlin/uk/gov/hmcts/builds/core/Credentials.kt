package uk.gov.hmcts.builds.core

data class JenkinsCredentials(val username: String, val token: String, val url: String? = null)

fun credentialsFromEnv(values: Map<String, String>): JenkinsCredentials? {
    val username = values["JENKINS_USERNAME"]
    val token = values["JENKINS_PASSWORD"]
    if (username.isNullOrEmpty() || token.isNullOrEmpty()) return null
    return JenkinsCredentials(username, token, values["JENKINS_URL"]?.takeIf { it.isNotEmpty() })
}

fun isAbsoluteHttpUrl(value: String): Boolean =
    try {
        val uri = java.net.URI(value.trim())
        uri.scheme?.lowercase() in setOf("http", "https") && !uri.host.isNullOrEmpty()
    } catch (_: java.net.URISyntaxException) {
        false
    }
