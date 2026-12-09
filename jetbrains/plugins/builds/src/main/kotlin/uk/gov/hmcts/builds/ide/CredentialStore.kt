package uk.gov.hmcts.builds.ide

import com.intellij.credentialStore.CredentialAttributes
import com.intellij.credentialStore.Credentials
import com.intellij.credentialStore.generateServiceName
import com.intellij.ide.passwordSafe.PasswordSafe
import com.intellij.openapi.diagnostic.logger
import uk.gov.hmcts.builds.core.DEFAULT_JENKINS_URL
import uk.gov.hmcts.builds.core.credentialsFromEnv
import uk.gov.hmcts.ide.common.parseEnvFile
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/**
 * Stored credentials win over the workspace's `.claude/.jenkins.env`, as in the VS Code extension.
 * Everything here may block on the OS keychain: call it off the EDT.
 */
object CredentialStore {
    private val log = logger<CredentialStore>()

    private fun attributes(name: String) = CredentialAttributes(generateServiceName("HMCTS Builds", name))

    private val jenkins = attributes("Jenkins")
    private val github = attributes("GitHub")

    data class Resolved(val url: String, val username: String, val token: String)

    fun load(workspaceRoot: Path?): Resolved? {
        val stored = PasswordSafe.instance.get(jenkins)
        val username = stored?.userName
        val token = stored?.getPasswordAsString()
        if (!username.isNullOrEmpty() && !token.isNullOrEmpty()) {
            return Resolved(BuildsSettings.getInstance().state.jenkinsUrl.ifBlank { DEFAULT_JENKINS_URL }, username, token)
        }
        return workspaceRoot?.let(::fromEnvFile)
    }

    private fun fromEnvFile(root: Path): Resolved? {
        val file = root.resolve(".claude").resolve(".jenkins.env")
        val creds =
            try {
                credentialsFromEnv(parseEnvFile(Files.readString(file)))
            } catch (e: IOException) {
                log.debug("No usable $file", e)
                null
            } ?: return null
        return Resolved(creds.url ?: DEFAULT_JENKINS_URL, creds.username, creds.token)
    }

    fun save(url: String, username: String, token: String) {
        BuildsSettings.getInstance().state.jenkinsUrl = url
        PasswordSafe.instance.set(jenkins, Credentials(username, token))
    }

    fun storedUsername(): String? = PasswordSafe.instance.get(jenkins)?.userName

    fun githubToken(): String? = PasswordSafe.instance.getPassword(github)?.takeIf { it.isNotEmpty() }

    fun saveGithubToken(token: String) = PasswordSafe.instance.setPassword(github, token)
}
