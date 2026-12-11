package uk.gov.hmcts.ide.common

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class EnvFileTest {
    @Test
    fun parsesKeyValueLinesSkippingCommentsBlanksAndJunk() {
        val parsed = parseEnvFile("# c\n\nJENKINS_URL=https://x\r\n  JENKINS_USERNAME = me \nnoequals\n=novalue\nTOKEN=a=b\n")
        assertEquals(mapOf("JENKINS_URL" to "https://x", "JENKINS_USERNAME" to "me", "TOKEN" to "a=b"), parsed)
    }
}
