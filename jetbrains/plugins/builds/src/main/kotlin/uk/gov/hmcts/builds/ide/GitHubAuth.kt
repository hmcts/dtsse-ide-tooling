package uk.gov.hmcts.builds.ide

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.util.EnvironmentUtil
import uk.gov.hmcts.ide.common.resolveExecutable
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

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

    private fun ghCliToken(): String? {
        val executable = resolveExecutable("gh", EnvironmentUtil.getValue("PATH")) ?: return null
        return try {
            val process =
                ProcessBuilder(executable, "auth", "token")
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .also { it.environment().putAll(EnvironmentUtil.getEnvironmentMap()) }
                    .start()
            process.outputStream.close()
            val output = CompletableFuture.supplyAsync { process.inputStream.bufferedReader().use { it.readText() } }
            try {
                val text = output.get(10, TimeUnit.SECONDS)
                if (process.waitFor(10, TimeUnit.SECONDS) && process.exitValue() == 0) text.trim().takeIf { it.isNotEmpty() } else null
            } catch (_: TimeoutException) {
                null
            } finally {
                process.destroyForcibly()
            }
        } catch (_: IOException) {
            null
        }
    }
}
