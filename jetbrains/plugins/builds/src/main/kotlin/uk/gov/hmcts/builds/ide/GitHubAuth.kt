package uk.gov.hmcts.builds.ide

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.util.EnvironmentUtil
import java.io.IOException
import java.util.concurrent.TimeUnit

object GitHubAuth {
    /** Asks for a token and saves it, then restarts the alerts so they use it. Must run on the EDT. */
    fun signIn(project: Project?) {
        val dialog = TokenDialog(project)
        if (!dialog.showAndGet()) return
        val token = dialog.value
        ApplicationManager.getApplication().executeOnPooledThread {
            CredentialStore.saveGithubToken(token)
            PrAlertService.getInstance().restart()
        }
    }

    /** A token saved by Sign in to GitHub, else `GITHUB_TOKEN`/`GH_TOKEN`, else the GitHub CLI's. Blocks: call off the EDT. */
    fun token(): String? =
        CredentialStore.githubToken()
            ?: listOf("GITHUB_TOKEN", "GH_TOKEN").firstNotNullOfOrNull { EnvironmentUtil.getValue(it)?.takeIf(String::isNotBlank) }
            ?: ghCliToken()

    private fun ghCliToken(): String? =
        try {
            val process = ProcessBuilder("gh", "auth", "token").also { it.environment().putAll(EnvironmentUtil.getEnvironmentMap()) }.start()
            process.outputStream.close()
            val output = process.inputStream.bufferedReader().use { it.readText() }
            if (!process.waitFor(10, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                null
            } else if (process.exitValue() == 0) {
                output.trim().takeIf { it.isNotEmpty() }
            } else {
                null
            }
        } catch (_: IOException) {
            null
        }
}
