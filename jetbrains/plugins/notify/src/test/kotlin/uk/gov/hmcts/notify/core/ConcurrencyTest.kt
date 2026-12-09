package uk.gov.hmcts.notify.core

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import uk.gov.hmcts.ide.common.CancelToken
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class ConcurrencyTest {
    private val pool = Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }

    @AfterEach
    fun close() {
        pool.shutdownNow()
    }

    @Test
    fun `runs serial tasks one at a time, in order`() {
        val serial = SerialExecutor(pool)
        val order = CopyOnWriteArrayList<Int>()
        val running = AtomicInteger()
        val overlapped = java.util.concurrent.atomic.AtomicBoolean(false)
        val done = CountDownLatch(20)
        for (i in 0 until 20) {
            serial.execute {
                if (running.incrementAndGet() > 1) overlapped.set(true)
                Thread.sleep(2)
                order.add(i)
                running.decrementAndGet()
                done.countDown()
            }
        }
        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertEquals((0 until 20).toList(), order)
        assertFalse(overlapped.get())
    }

    @Test
    fun `reports a serial task that throws`() {
        val errors = CopyOnWriteArrayList<String>()
        val serial = SerialExecutor(pool) { errors.add(it.message.orEmpty()) }
        val done = CountDownLatch(1)
        serial.execute { throw IllegalStateException("boom") }
        serial.execute { done.countDown() }
        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertEquals(listOf("boom"), errors)
    }

    @Test
    fun `keeps running serial tasks after one throws`() {
        val serial = SerialExecutor(pool)
        val done = CountDownLatch(1)
        serial.execute { throw IllegalStateException("boom") }
        serial.execute { done.countDown() }
        assertTrue(done.await(5, TimeUnit.SECONDS))
    }

    private class Recorder(val gate: CountDownLatch? = null) : LatestRendererHandlers<String, String> {
        val events = CopyOnWriteArrayList<String>()

        override fun run(request: String, seq: Int, cancel: CancelToken): String {
            events.add("run $request")
            gate?.takeIf { request == "first" }?.await(5, TimeUnit.SECONDS)
            if (cancel.isCancelled) throw java.util.concurrent.CancellationException()
            if (request == "bad") throw IllegalStateException("bad request")
            return request.uppercase()
        }

        override fun onStart(seq: Int) {
            events.add("start $seq")
        }

        override fun onResult(seq: Int, result: String) {
            events.add("result $seq $result")
        }

        override fun onError(seq: Int, error: Throwable, request: String) {
            events.add("error $seq ${error.message} $request")
        }
    }

    private fun until(condition: () -> Boolean) = uk.gov.hmcts.notify.core.until("the renderer") { condition() }

    @Test
    fun `renders the newest of the requests that arrive while one is running`() {
        val gate = CountDownLatch(1)
        val handlers = Recorder(gate)
        val renderer = LatestRenderer(pool, handlers)
        assertEquals(1, renderer.request("first"))
        until { "run first" in handlers.events }
        assertEquals(2, renderer.request("second"))
        assertEquals(3, renderer.request("third"))
        gate.countDown()
        until { "result 3 THIRD" in handlers.events }
        assertEquals(listOf("start 1", "run first", "start 3", "run third", "result 3 THIRD"), handlers.events.toList())
    }

    @Test
    fun `delivers nothing for a request overtaken or cancelled while it ran`() {
        val gate = CountDownLatch(1)
        val handlers = Recorder(gate)
        val renderer = LatestRenderer(pool, handlers)
        renderer.request("first")
        until { "run first" in handlers.events }
        renderer.cancel()
        gate.countDown()
        Thread.sleep(150)
        assertEquals(listOf("start 1", "run first"), handlers.events.toList())

        renderer.request("again")
        until { "result 3 AGAIN" in handlers.events }
    }

    @Test
    fun `reports a failure with the request that caused it`() {
        val handlers = Recorder()
        val renderer = LatestRenderer(pool, handlers)
        renderer.request("bad")
        until { handlers.events.any { it.startsWith("error") } }
        assertEquals("error 1 bad request bad", handlers.events.last())
        renderer.request("ok")
        until { "result 2 OK" in handlers.events }
    }
}
