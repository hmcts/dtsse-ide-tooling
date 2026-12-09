package uk.gov.hmcts.notify.core

import uk.gov.hmcts.notify.tools.CancelToken
import java.util.concurrent.Executor

/** Runs tasks on [pool] one at a time, in the order they were submitted. */
class SerialExecutor(private val pool: Executor) : Executor {
    private val queue = ArrayDeque<Runnable>()
    private var running = false

    override fun execute(command: Runnable) {
        val start =
            synchronized(queue) {
                queue.addLast(command)
                (!running).also { if (it) running = true }
            }
        if (start) pool.execute(::drain)
    }

    private fun drain() {
        while (true) {
            val next = synchronized(queue) { queue.removeFirstOrNull().also { if (it == null) running = false } } ?: return
            try {
                next.run()
            } catch (_: Throwable) {
            }
        }
    }
}

interface LatestRendererHandlers<Request, Result> {
    fun run(request: Request, seq: Int, cancel: CancelToken): Result

    fun onStart(seq: Int)

    fun onResult(seq: Int, result: Result)

    fun onError(seq: Int, error: Throwable, request: Request)
}

/**
 * Runs one render at a time and keeps only the newest waiting request. Every request gets a sequence number, and a
 * result is delivered only if no newer request or cancel has been made since.
 */
class LatestRenderer<Request, Result>(
    private val pool: Executor,
    private val handlers: LatestRendererHandlers<Request, Result>,
) {
    private class Pending<Request>(val request: Request, val seq: Int)

    private val lock = Any()
    private var seq = 0
    private var running = false
    private var pending: Pending<Request>? = null
    private var inFlight: CancelToken? = null

    fun request(request: Request): Int {
        var mine = 0
        val start =
            synchronized(lock) {
                mine = ++seq
                pending = Pending(request, mine)
                (!running).also { if (it) running = true }
            }
        if (start) pool.execute(::drain)
        return mine
    }

    /** Drops the waiting request and aborts the running one, so neither delivers anything. */
    fun cancel() {
        val token =
            synchronized(lock) {
                seq++
                pending = null
                inFlight
            }
        token?.cancel()
    }

    private fun drain() {
        while (true) {
            val token = CancelToken()
            val next =
                synchronized(lock) {
                    val p = pending
                    pending = null
                    if (p == null) running = false else inFlight = token
                    p
                } ?: return
            try {
                handlers.onStart(next.seq)
                val result = handlers.run(next.request, next.seq, token)
                deliverIfCurrent(next.seq) { handlers.onResult(next.seq, result) }
            } catch (e: Throwable) {
                deliverIfCurrent(next.seq) { handlers.onError(next.seq, e, next.request) }
            } finally {
                synchronized(lock) { inFlight = null }
            }
        }
    }

    private inline fun deliverIfCurrent(seq: Int, deliver: () -> Unit) {
        synchronized(lock) { if (seq == this.seq) deliver() }
    }
}
