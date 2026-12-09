package uk.gov.hmcts.templatepreview.core.library

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.io.IOException

private const val REVOKED = "revoked"

class LibraryAuthTest {
    private fun providers(saved: () -> String?, env: () -> String? = { null }, gh: () -> String?) =
        listOf(TokenProvider(TokenSource.SAVED, saved), TokenProvider(TokenSource.ENV, env), TokenProvider(TokenSource.GH, gh))

    @Test
    fun `prefers the saved token, then the environment, and falls back to the GitHub CLI`() {
        assertEquals(Token("saved", TokenSource.SAVED), resolveToken(providers({ "saved" }, { "env" }, { "cli" })))
        assertEquals(Token("env", TokenSource.ENV), resolveToken(providers({ null }, { "env" }, { "cli" })))
        assertEquals(Token("cli", TokenSource.GH), resolveToken(providers({ null }, { null }, { "cli" })))
        assertNull(resolveToken(providers({ throw IllegalStateException("no") }, { null }, { null })))
    }

    @Test
    fun `passes over tokens GitHub rejected`() {
        val all = providers({ REVOKED }, { null }, { "cli" })
        assertEquals(Token("cli", TokenSource.GH), resolveToken(all, setOf(REVOKED)))
        assertNull(resolveToken(all, setOf(REVOKED, "cli")))
    }

    @Test
    fun `reads gh's token, and gives up quietly when gh is missing or signed out`() {
        val args = ArrayList<List<String>>()
        val ok = ghToken { command, _ ->
            args.add(command)
            CommandOutput(0, "gho_abc\n")
        }
        assertEquals("gho_abc", ok)
        assertEquals(listOf(listOf("gh", "auth", "token", "--hostname", "github.com")), args)
        assertNull(ghToken { _, _ -> throw IOException("Cannot run program \"gh\": error=2, No such file or directory") })
        assertNull(ghToken { _, _ -> CommandOutput(0, "") })
        assertNull(ghToken { _, _ -> CommandOutput(1, "gho_abc") })
    }

    @Test
    fun `ProcessRunner times out a command that never exits, and passes the executable through`() {
        org.junit.jupiter.api.Assumptions.assumeTrue(java.io.File("/bin/sleep").canExecute())
        val started = System.nanoTime()
        org.junit.jupiter.api.Assertions.assertThrows(IOException::class.java) { ProcessRunner().run(listOf("/bin/sleep", "30"), 300) }
        org.junit.jupiter.api.Assertions.assertTrue((System.nanoTime() - started) / 1_000_000 < 10_000)

        val args = ArrayList<List<String>>()
        ghToken("/opt/homebrew/bin/gh") { command, _ -> args.add(command); CommandOutput(0, "t") }
        assertEquals("/opt/homebrew/bin/gh", args[0][0])
    }
}
