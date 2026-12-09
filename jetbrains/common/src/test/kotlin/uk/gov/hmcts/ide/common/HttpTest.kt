package uk.gov.hmcts.ide.common

import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress

class HttpTest {
    @Test
    fun encodesBasicAuth() = assertEquals("Basic dTp0", basicAuth("u", "t"))

    @Test
    fun encodesCharactersAUriRejectsInJenkinsTreeSelectors() {
        val uri = JdkHttpTransport.toUri("https://j/api/json?tree=builds[number,url]{0,5}")
        assertEquals("https://j/api/json?tree=builds%5Bnumber,url%5D%7B0,5%7D", uri.toString())
    }

    @Test
    fun followsRedirectsAndReportsTheFinalUrl() {
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/old") { exchange ->
            exchange.responseHeaders.add("Location", "/new")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        server.createContext("/new") { exchange ->
            val body = "moved".toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val result = JdkHttpTransport.send(HttpCall("$base/old"))
            assertEquals(200, result.status)
            assertEquals("moved", result.body)
            assertEquals("$base/new", result.url)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun reportsAnInvalidUrlAsAnIoFailure() {
        assertThrows(IOException::class.java) { JdkHttpTransport.send(HttpCall("http://exa mple.com:badport/")) }
    }

    @Test
    fun cancelTokenRunsListenersOnceAndAtOnceForALateListener() {
        val token = CancelToken()
        var count = 0
        token.onCancel { count++ }
        token.cancel()
        token.cancel()
        assertEquals(1, count)
        token.onCancel { count++ }
        assertEquals(2, count)
        assertTrue(token.isCancelled)
    }
}
