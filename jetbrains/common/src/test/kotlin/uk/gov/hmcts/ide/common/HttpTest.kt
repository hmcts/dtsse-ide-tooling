package uk.gov.hmcts.ide.common

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class HttpTest {
    @Test
    fun encodesBasicAuth() = assertEquals("Basic dTp0", basicAuth("u", "t"))

    @Test
    fun encodesCharactersAUriRejectsInJenkinsTreeSelectors() {
        val uri = JdkHttpTransport.toUri("https://j/api/json?tree=builds[number,url]{0,5}")
        assertEquals("https://j/api/json?tree=builds%5Bnumber,url%5D%7B0,5%7D", uri.toString())
    }
}
