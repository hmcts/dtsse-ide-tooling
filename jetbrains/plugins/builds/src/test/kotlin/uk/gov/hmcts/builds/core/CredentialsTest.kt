package uk.gov.hmcts.builds.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class CredentialsTest {
    @Test
    fun buildsCredentials() {
        assertEquals(JenkinsCredentials("u", "t"), credentialsFromEnv(mapOf("JENKINS_USERNAME" to "u", "JENKINS_PASSWORD" to "t")))
        assertEquals(
            JenkinsCredentials("u", "t", "https://j"),
            credentialsFromEnv(mapOf("JENKINS_URL" to "https://j", "JENKINS_USERNAME" to "u", "JENKINS_PASSWORD" to "t")),
        )
        assertNull(credentialsFromEnv(mapOf("JENKINS_USERNAME" to "u")))
        assertNull(credentialsFromEnv(mapOf("JENKINS_PASSWORD" to "t")))
    }
}
