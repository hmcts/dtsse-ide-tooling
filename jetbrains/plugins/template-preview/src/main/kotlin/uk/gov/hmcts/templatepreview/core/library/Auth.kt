package uk.gov.hmcts.templatepreview.core.library

import java.io.IOException
import java.util.concurrent.TimeUnit

enum class TokenSource { SAVED, ENV, GH }

data class Token(val value: String, val source: TokenSource)

/** A place a GitHub token may come from; a source that throws is skipped. */
class TokenProvider(val source: TokenSource, val read: () -> String?)

/**
 * The first token available, in the order given. Tokens in [rejected], which GitHub answered 401 for, are
 * passed over, so a revoked token falls through to the next source.
 */
fun resolveToken(providers: List<TokenProvider>, rejected: Set<String> = emptySet()): Token? {
    for (provider in providers) {
        val value = try {
            provider.read()
        } catch (_: Exception) {
            null
        }
        if (!value.isNullOrEmpty() && value !in rejected) return Token(value, provider.source)
    }
    return null
}

class CommandOutput(val exitCode: Int, val stdout: String)

/** Runs a command and returns its output, or throws [IOException] when it can't be started or times out. */
fun interface CommandRunner {
    fun run(command: List<String>, timeoutMs: Long): CommandOutput
}

class ProcessRunner(private val environment: Map<String, String>? = null) : CommandRunner {
    override fun run(command: List<String>, timeoutMs: Long): CommandOutput {
        val builder = ProcessBuilder(command)
        environment?.let { builder.environment().putAll(it) }
        val process = builder.start()
        process.outputStream.close()
        val output = process.inputStream.bufferedReader().use { it.readText() }
        if (!process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
            process.destroyForcibly()
            throw IOException("${command.first()} timed out")
        }
        return CommandOutput(process.exitValue(), output)
    }
}

/** The GitHub CLI's token for github.com, or null when `gh` isn't installed or signed in. */
fun ghToken(run: CommandRunner = ProcessRunner()): String? =
    try {
        val output = run.run(listOf("gh", "auth", "token", "--hostname", "github.com"), 5000)
        output.stdout.trim().takeIf { output.exitCode == 0 && it.isNotEmpty() }
    } catch (_: IOException) {
        null
    }
