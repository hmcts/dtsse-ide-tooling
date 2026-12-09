package uk.gov.hmcts.notify.tools

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

private class Runs(private var result: CommandResult) : CommandRunner {
    val calls = ArrayList<Triple<String, List<String>, Long>>()

    fun answer(stdout: String) {
        result = CommandResult(0, stdout)
    }

    fun fail(stderr: String, startFailed: Boolean = false, timedOut: Boolean = false) {
        result = CommandResult(1, stderr = stderr, startFailed = startFailed, timedOut = timedOut, message = "Command failed")
    }

    override fun run(file: String, args: List<String>, timeoutMs: Long): CommandResult {
        calls.add(Triple(file, args, timeoutMs))
        return result
    }
}

class ReadSecretTest {
    private val runner = Runs(CommandResult(0, ""))

    private fun read(vault: String = "amp-aat", secret: String = "x", windows: Boolean = false, pathEnv: String? = null) =
        readSecret(vault, secret, runner, windows, pathEnv)

    @Test
    fun `runs az without a shell and returns the trimmed value`() {
        runner.answer("the-key\n")
        assertEquals("the-key", read("sptribs-aat", "uk-gov-notify-api-key"))
        val (file, args, timeout) = runner.calls.single()
        assertEquals("az", file)
        assertEquals(listOf("keyvault", "secret", "show", "--vault-name", "sptribs-aat", "--name", "uk-gov-notify-api-key", "--query", "value", "-o", "tsv"), args)
        assertEquals(60_000L, timeout)
    }

    @Test
    fun `starts az from the directory on the given PATH that holds it`() {
        val dir = java.nio.file.Files.createTempDirectory("az-path")
        try {
            val az = java.nio.file.Files.createFile(dir.resolve("az")).toFile().apply { setExecutable(true) }
            runner.answer("k")
            read(pathEnv = "/nonexistent" + java.io.File.pathSeparator + dir)
            assertEquals(az.path, runner.calls.single().first)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `starts az through cmd on Windows`() {
        runner.answer("k")
        read("v", "s", windows = true)
        val (file, args) = runner.calls.single()
        assertEquals("cmd.exe", file)
        assertEquals(listOf("/d", "/s", "/c", "az", "keyvault", "secret", "show"), args.take(7))
    }

    private fun assertExplained(expected: String, vault: String = "amp-aat") {
        assertEquals(expected, assertThrows(KeyVaultError::class.java) { read(vault) }.message)
    }

    @Test
    fun `explains az is missing`() {
        runner.fail("", startFailed = true)
        assertExplained("The Azure CLI (az) isn't installed or isn't on the PATH. Install it, then run `az login`.")
        runner.fail("'az' is not recognized as an internal or external command")
        assertExplained("The Azure CLI (az) isn't installed or isn't on the PATH. Install it, then run `az login`.")
    }

    @Test
    fun `explains not signed in`() {
        runner.fail("ERROR: Please run 'az login' to setup account.")
        assertExplained("Your Azure CLI session has expired or you are not signed in: run `az login`, then try again.")
    }

    @Test
    fun `explains the login expired`() {
        runner.fail("ERROR: AADSTS700082: The refresh token has expired due to inactivity.")
        assertExplained("Your Azure CLI session has expired or you are not signed in: run `az login`, then try again.")
    }

    @Test
    fun `explains no access`() {
        runner.fail("ERROR: (Forbidden) The user, group or application does not have secrets get permission on key vault 'amp-aat'.")
        assertExplained("Forbidden: you have no read access to secrets in the Key Vault amp-aat.")
    }

    @Test
    fun `explains no such secret`() {
        runner.fail("ERROR: (SecretNotFound) A secret with (name/id) x was not found in this key vault.")
        assertExplained("The Key Vault amp-aat has no secret named x.")
    }

    @Test
    fun `explains an unreachable vault`() {
        runner.fail("Name or service not known")
        assertExplained("Couldn't reach the Key Vault amp-aat: check the name and your network.")
    }

    @Test
    fun `explains a timeout`() {
        runner.fail("", timedOut = true)
        assertExplained("az took longer than 60s to read x from amp-aat.")
    }

    @Test
    fun `explains anything else with the first line of stderr`() {
        runner.fail("ERROR: something odd\nmore")
        assertExplained("az couldn't read x from amp-aat: ERROR: something odd")
        runner.fail("")
        assertExplained("az couldn't read x from amp-aat: Command failed")
    }

    @Test
    fun `refuses an empty secret`() {
        runner.answer("\n")
        assertEquals("The secret s in v is empty.", assertThrows(KeyVaultError::class.java) { read("v", "s") }.message)
    }

    @Test
    fun `refuses names that are not letters, digits and hyphens, without running az`() {
        runner.answer("the-key")
        for ((vault, secret) in listOf("v & calc" to "s", "v" to "s|x", "-v" to "s", "" to "s")) {
            assertThrows(KeyVaultError::class.java) { read(vault, secret) }
        }
        assertEquals(0, runner.calls.size)
    }
}

class ProcessCommandRunnerTest {
    private val unix = !System.getProperty("os.name").startsWith("Windows")

    @Test
    fun `captures output and the exit code`() {
        assumeFalse(!unix)
        val result = ProcessCommandRunner.run("sh", listOf("-c", "echo out; echo err >&2; exit 3"), 10_000)
        assertEquals(3, result.exitCode)
        assertEquals("out\n", result.stdout)
        assertEquals("err\n", result.stderr)
        assertFalse(result.startFailed)
    }

    @Test
    fun `reports a program that is not there`() {
        assertTrue(ProcessCommandRunner.run("hmcts-notify-no-such-program", emptyList(), 10_000).startFailed)
    }

    @Test
    fun `stops a program that runs too long`() {
        assumeFalse(!unix)
        val result = ProcessCommandRunner.run("sh", listOf("-c", "sleep 30"), 300)
        assertTrue(result.timedOut)
    }
}

class KeyStoreTest {
    @Test
    fun `reads each key once until it is forgotten`() {
        val reads = AtomicInteger()
        val keys = KeyStore { vault, secret ->
            reads.incrementAndGet()
            "$vault:$secret"
        }
        assertEquals("v:s", keys.get("v", "s"))
        assertEquals("v:s", keys.get("v", "s"))
        assertEquals(1, reads.get())
        assertTrue(keys.has("v", "s"))
        keys.forget()
        assertFalse(keys.has("v", "s"))
        keys.get("v", "s")
        assertEquals(2, reads.get())
    }

    @Test
    fun `doesn't keep a failed read`() {
        val results = ArrayDeque<() -> String>(listOf({ throw KeyVaultError("no") }, { "key" }))
        val keys = KeyStore { _, _ -> results.removeFirst()() }
        assertEquals("no", assertThrows(KeyVaultError::class.java) { keys.get("v", "s") }.message)
        assertFalse(keys.has("v", "s"))
        assertEquals("key", keys.get("v", "s"))
    }

    @Test
    fun `shares one read between callers asking at the same time`() {
        val reads = AtomicInteger()
        val release = CountDownLatch(1)
        val keys = KeyStore { _, _ ->
            reads.incrementAndGet()
            assertTrue(release.await(5, TimeUnit.SECONDS))
            "key"
        }
        val pool = Executors.newFixedThreadPool(4)
        try {
            val results = (1..4).map { pool.submit<String> { keys.get("v", "s") } }
            Thread.sleep(150)
            release.countDown()
            assertEquals(listOf("key", "key", "key", "key"), results.map { it.get(5, TimeUnit.SECONDS) })
            assertEquals(1, reads.get())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `gives every waiting caller the failure of the shared read`() {
        val release = CountDownLatch(1)
        val keys = KeyStore { _, _ ->
            assertTrue(release.await(5, TimeUnit.SECONDS))
            throw KeyVaultError("down")
        }
        val pool = Executors.newFixedThreadPool(2)
        try {
            val results = (1..2).map { pool.submit<String> { keys.get("v", "s") } }
            Thread.sleep(150)
            release.countDown()
            for (result in results) {
                val error = assertThrows(java.util.concurrent.ExecutionException::class.java) { result.get(5, TimeUnit.SECONDS) }
                assertEquals("down", error.cause?.message)
            }
        } finally {
            pool.shutdownNow()
        }
    }
}
