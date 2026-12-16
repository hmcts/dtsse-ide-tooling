package uk.gov.hmcts.builds.core

import uk.gov.hmcts.ide.common.HttpCall
import uk.gov.hmcts.ide.common.HttpResult
import uk.gov.hmcts.ide.common.HttpTransport
import java.io.IOException

/** Records every call and answers with whatever [handler] returns. */
class FakeTransport(private val handler: (HttpCall) -> HttpResult) : HttpTransport {
    val calls = ArrayList<HttpCall>()

    override fun send(call: HttpCall): HttpResult {
        calls.add(call)
        return handler(call)
    }

    companion object {
        fun json(body: String, status: Int = 200, url: String = "https://j/") = FakeTransport { HttpResult(status, body, url) }

        fun status(status: Int) = FakeTransport { HttpResult(status, "", "https://j/") }

        fun offline(message: String) = FakeTransport { throw IOException(message) }
    }
}

fun repoEntry(path: String, product: String? = null): RepoEntry {
    val name = path.substringAfterLast('/')
    return RepoEntry(path = path, name = name, slug = "hmcts/$name", product = product)
}
