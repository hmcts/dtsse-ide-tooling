package uk.gov.hmcts.notify.tools

import uk.gov.hmcts.ide.common.resolveExecutable
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

/** A failure to read a secret, with a message to show a person. */
class KeyVaultError(message: String) : Exception(message)

/**
 * What a finished `az` run left behind. [startFailed] means the program could not be started at all, and
 * [timedOut] that it was stopped for running too long.
 */
data class CommandResult(
    val exitCode: Int,
    val stdout: String = "",
    val stderr: String = "",
    val startFailed: Boolean = false,
    val timedOut: Boolean = false,
    /** What the platform said when the run failed, for when stderr says nothing. */
    val message: String = "",
)

/** Runs a program without a shell. */
fun interface CommandRunner {
    fun run(file: String, args: List<String>, timeoutMs: Long): CommandResult
}

object ProcessCommandRunner : CommandRunner {
    override fun run(file: String, args: List<String>, timeoutMs: Long): CommandResult {
        val process =
            try {
                ProcessBuilder(listOf(file) + args).redirectInput(ProcessBuilder.Redirect.from(nullFile())).start()
            } catch (e: IOException) {
                return CommandResult(-1, startFailed = true, message = e.message.orEmpty())
            }
        val out = StringBuilder()
        val err = StringBuilder()
        val readers =
            listOf(process.inputStream to out, process.errorStream to err).map { (stream, sink) ->
                Thread {
                    stream.bufferedReader().use { sink.append(it.readText()) }
                }.apply {
                    isDaemon = true
                    start()
                }
            }
        val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        if (!finished) process.destroyForcibly().waitFor()
        readers.forEach { it.join(2_000) }
        return CommandResult(
            exitCode = if (finished) process.exitValue() else -1,
            stdout = out.toString(),
            stderr = err.toString(),
            timedOut = !finished,
            message = if (finished) "az exited with code ${process.exitValue()}" else "",
        )
    }

    private fun nullFile() = java.io.File(if (System.getProperty("os.name").startsWith("Windows")) "NUL" else "/dev/null")
}

const val KEY_VAULT_TIMEOUT_MS = 60_000L

private fun explain(result: CommandResult, vault: String, secret: String): KeyVaultError {
    val stderr = result.stderr
    if (result.startFailed || Regex("is not recognized as an internal or external command", RegexOption.IGNORE_CASE).containsMatchIn(stderr)) {
        return KeyVaultError("The Azure CLI (az) isn't installed or isn't on the PATH. Install it, then run `az login`.")
    }
    if (result.timedOut) return KeyVaultError("az took longer than ${KEY_VAULT_TIMEOUT_MS / 1000}s to read $secret from $vault.")
    fun matches(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE).containsMatchIn(stderr)
    return when {
        matches("az login|AADSTS|refresh token|InteractionRequired|expired|not logged in") ->
            KeyVaultError("Your Azure CLI session has expired or you are not signed in: run `az login`, then try again.")
        matches("Forbidden|does not have secrets get permission|AuthorizationFailed|\\b403\\b") ->
            KeyVaultError("Forbidden: you have no read access to secrets in the Key Vault $vault.")
        matches("SecretNotFound") -> KeyVaultError("The Key Vault $vault has no secret named $secret.")
        matches("getaddrinfo|ENOTFOUND|Failed to resolve|Name or service not known") ->
            KeyVaultError("Couldn't reach the Key Vault $vault: check the name and your network.")
        else -> {
            val detail = stderr.lines().map { jsTrim(it) }.firstOrNull { it.isNotEmpty() } ?: result.message
            KeyVaultError("az couldn't read $secret from $vault: $detail")
        }
    }
}

/**
 * Reads a secret with the user's own `az` login, without a shell. Throws [KeyVaultError].
 *
 * @param windows whether `az` is `az.cmd`, which can only be started through cmd.exe. The names are checked against
 *     [SAFE_NAME] first, so cmd.exe has nothing to expand.
 * @param pathEnv the PATH `az` is looked up on, which for an IDE started from the desktop is not the process PATH; the
 *     bare name is used when `az` is not found there.
 */
fun readSecret(
    vault: String,
    secret: String,
    runner: CommandRunner = ProcessCommandRunner,
    windows: Boolean = System.getProperty("os.name").startsWith("Windows"),
    pathEnv: String? = System.getenv("PATH"),
): String {
    if (!SAFE_NAME.matches(vault) || !SAFE_NAME.matches(secret)) {
        throw KeyVaultError("Key Vault and secret names are letters, digits and hyphens, and start with a letter or digit.")
    }
    val args = listOf("keyvault", "secret", "show", "--vault-name", vault, "--name", secret, "--query", "value", "-o", "tsv")
    val result =
        if (windows) {
            runner.run("cmd.exe", listOf("/d", "/s", "/c", "az") + args, KEY_VAULT_TIMEOUT_MS)
        } else {
            runner.run(resolveExecutable("az", pathEnv) ?: "az", args, KEY_VAULT_TIMEOUT_MS)
        }
    if (result.startFailed || result.timedOut || result.exitCode != 0) throw explain(result, vault, secret)
    val value = jsTrim(result.stdout)
    if (value.isEmpty()) throw KeyVaultError("The secret $secret in $vault is empty.")
    return value
}

/** Keeps keys read from Key Vault in memory for the session; nothing is written to disk. A failed read isn't kept. */
class KeyStore(private val read: (vault: String, secret: String) -> String = { vault, secret -> readSecret(vault, secret) }) {
    private val keys = ConcurrentHashMap<String, CompletableFuture<String>>()

    /** Blocks while the key is read; callers asking for the same key meanwhile share that read. */
    fun get(vault: String, secret: String): String {
        val id = "$vault/$secret"
        val mine = CompletableFuture<String>()
        val existing = keys.putIfAbsent(id, mine)
        if (existing == null) {
            try {
                mine.complete(read(vault, secret))
            } catch (e: Throwable) {
                keys.remove(id, mine)
                mine.completeExceptionally(e)
                throw e
            }
            return mine.get()
        }
        try {
            return existing.get()
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }
    }

    fun has(vault: String, secret: String): Boolean = keys.containsKey("$vault/$secret")

    fun forget() {
        keys.clear()
    }
}
