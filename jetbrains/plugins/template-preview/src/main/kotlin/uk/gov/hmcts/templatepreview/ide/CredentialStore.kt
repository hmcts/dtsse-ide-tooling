package uk.gov.hmcts.templatepreview.ide

import com.intellij.credentialStore.CredentialAttributes
import com.intellij.credentialStore.generateServiceName
import com.intellij.ide.passwordSafe.PasswordSafe
import com.intellij.util.EnvironmentUtil
import uk.gov.hmcts.ide.common.resolveExecutable
import uk.gov.hmcts.templatepreview.core.library.ProcessRunner
import uk.gov.hmcts.templatepreview.core.library.TokenProvider
import uk.gov.hmcts.templatepreview.core.library.TokenSource
import uk.gov.hmcts.templatepreview.core.library.ghToken

/** The GitHub token for listing and downloading templates. Everything here may block on the OS keychain: call it off the EDT. */
object CredentialStore {
    private val github = CredentialAttributes(generateServiceName("HMCTS Template Preview", "GitHub"))

    fun githubToken(): String? = PasswordSafe.instance.getPassword(github)?.takeIf { it.isNotEmpty() }

    fun saveGithubToken(token: String) = PasswordSafe.instance.setPassword(github, token)

    /** A token saved by Sign in to GitHub, else `GITHUB_TOKEN` or `GH_TOKEN`, else the GitHub CLI's. */
    fun providers(): List<TokenProvider> =
        listOf(
            TokenProvider(TokenSource.SAVED, ::githubToken),
            TokenProvider(TokenSource.ENV) {
                listOf("GITHUB_TOKEN", "GH_TOKEN").firstNotNullOfOrNull { EnvironmentUtil.getValue(it)?.takeIf(String::isNotBlank) }
            },
            TokenProvider(TokenSource.GH) {
                ghToken(resolveExecutable("gh", EnvironmentUtil.getValue("PATH")) ?: "gh", ProcessRunner(EnvironmentUtil.getEnvironmentMap()))
            },
        )
}
