package uk.gov.hmcts.ide.common

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class CommandTest {
    private fun exists(vararg present: String): (String) -> Boolean = { it in present }

    @Test
    fun splitsOnWhitespace() {
        assertEquals(SplitCommand("hai", listOf("--bg", "--x")), splitCommand("  hai --bg  --x "))
        assertEquals(SplitCommand("hai", emptyList()), splitCommand("hai"))
        assertEquals(SplitCommand("", emptyList()), splitCommand(""))
    }

    @Test
    fun findsACommandInPath() {
        assertEquals("/b/hai", findOnPath("hai", "/a::/b", exists("/b/hai"), separator = ":"))
    }

    @Test
    fun triesExtensions() {
        assertEquals("/a/hai.cmd", findOnPath("hai", "/a", exists("/a/hai.cmd"), listOf("", ".cmd"), separator = ":"))
    }

    @Test
    fun returnsNullWhenAbsentEmptyOrPathUnset() {
        assertNull(findOnPath("hai", "/a", exists(), separator = ":"))
        assertNull(findOnPath("hai", null, exists(), separator = ":"))
        assertNull(findOnPath("", "/a", exists(), separator = ":"))
    }

    @Test
    fun checksExplicitPathsDirectly() {
        assertEquals("/x/hai", findOnPath("/x/hai", "", exists("/x/hai")))
        assertNull(findOnPath(".\\hai", "", exists()))
    }

    @Test
    fun mapsVpnExitCodes() {
        assertEquals(VpnState.UP, vpnStateFromExit(0, false))
        assertEquals(VpnState.DOWN, vpnStateFromExit(1, false))
        assertEquals(VpnState.UNKNOWN, vpnStateFromExit(null, false))
        assertEquals(VpnState.UNKNOWN, vpnStateFromExit(127, true))
    }

    @Test
    fun resolvesAgainstTheGivenPathOnly() {
        assertEquals("/b/gh", resolveExecutable("gh", "/a:/b", windows = false, exists = exists("/b/gh")))
        assertNull(resolveExecutable("gh", "/a", windows = false, exists = exists("/b/gh")))
    }

    @Test
    fun resolvesWindowsExtensions() {
        assertEquals("/a/gh.exe", resolveExecutable("gh", "/a", windows = true, exists = exists("/a/gh.exe")))
    }
}
