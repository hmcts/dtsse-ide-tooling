package uk.gov.hmcts.notify.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import uk.gov.hmcts.ide.common.HttpCall
import uk.gov.hmcts.ide.common.HttpResult
import uk.gov.hmcts.ide.common.HttpTransport
import java.nio.file.Path
import java.util.Base64
import java.util.concurrent.CancellationException
import java.util.concurrent.CopyOnWriteArrayList

const val SERVICE = "26785a09-ab16-4eb0-8407-a37497a57506"
const val SECRET = "3d844edf-8d35-48ac-975b-e847b4f122b0"

/** A key in Notify's format, made up for tests. */
const val KEY = "my_test_key-$SERVICE-$SECRET"

const val TEMPLATE_ID = "9c8b7a6d-0000-4000-8000-000000000001"
const val TEMPLATE_SUBJECT = "Hearing for ((case number))"
const val TEMPLATE_BODY = "Dear ((name)),\n\n((remote??Join by video.))"
const val TEMPLATE_JSON =
    """{"id":"$TEMPLATE_ID","type":"email","name":"Hearing notice","version":3,"subject":"$TEMPLATE_SUBJECT","body":"Dear ((name)),\n\n((remote??Join by video.))"}"""

fun obj(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

fun issuerOf(authorization: String): String =
    obj(String(Base64.getUrlDecoder().decode(authorization.removePrefix("Bearer ").split(".")[1]))).getValue("iss").jsonPrimitive.content

private fun reply(status: Int, body: String) = HttpResult(status, body, "")

/** A Notify API that answers after [delayMs], unless the request is cancelled first. */
class FakeNotify(private val delayMs: Long = 0) : HttpTransport {
    class Call(val method: String, val path: String, val body: JsonObject?, val token: String)

    val calls = CopyOnWriteArrayList<Call>()

    @Volatile var listFails = false

    @Volatile var previewFails = false

    override fun send(request: HttpCall): HttpResult {
        val path = request.url.removePrefix("https://notify.test")
        val body = request.body?.let(::obj)
        calls.add(Call(request.method, path, body, request.headers.getValue("Authorization")))
        val deadline = System.currentTimeMillis() + delayMs
        while (System.currentTimeMillis() < deadline) {
            if (request.cancel?.isCancelled == true) throw CancellationException()
            Thread.sleep(5)
        }
        return when (path) {
            "/v2/templates" -> if (listFails) reply(500, "down") else reply(200, """{"templates":[$TEMPLATE_JSON]}""")
            "/v2/template/$TEMPLATE_ID" -> reply(200, TEMPLATE_JSON)
            "/v2/template/$TEMPLATE_ID/preview" -> if (previewFails) {
                reply(400, """{"status_code":400,"errors":[{"error":"BadRequestError","message":"Missing personalisation: name"}]}""")
            } else {
                val p = body!!.getValue("personalisation").jsonObject
                val name = p.getValue("name").jsonPrimitive.content
                val caseNumber = p.getValue("case number").jsonPrimitive.content
                reply(
                    200,
                    """{"id":"$TEMPLATE_ID","type":"email","version":3,"subject":"Hearing for $caseNumber","body":"Dear $name","html":"<p>Dear $name</p>"}""",
                )
            }
            else -> reply(404, """{"status_code":404,"errors":[{"error":"NoResultFound","message":"No result found"}]}""")
        }
    }
}

/** An editor panel that records what the session does to it. */
class FakePanel(title: String, private val onMessage: (String) -> Unit) : EditorPanel {
    @Volatile var title: String = title
        private set

    val posted = CopyOnWriteArrayList<JsonObject>()
    val opened = CopyOnWriteArrayList<String>()
    val diffs = CopyOnWriteArrayList<Triple<String, DiffSide, DiffSide>>()
    val errors = CopyOnWriteArrayList<String>()
    val log = CopyOnWriteArrayList<String>()

    @Volatile var revealed = 0

    @Volatile var clipboard: String? = null

    @Volatile var chosen: Path? = null

    @Volatile var failSetTitle = false

    fun send(json: String) = onMessage(json)

    fun posted(type: String): List<JsonObject> = posted.filter { it["type"]?.jsonPrimitive?.content == type }

    override fun reveal() {
        revealed++
    }

    override fun post(json: String) {
        posted.add(obj(json))
    }

    override fun setTitle(title: String) {
        if (failSetTitle) throw IllegalStateException("no title")
        this.title = title
    }

    override fun copyToClipboard(text: String) {
        clipboard = text
    }

    override fun openExternal(url: String) {
        opened.add(url)
    }

    override fun showDiff(title: String, left: DiffSide, right: DiffSide) {
        diffs.add(Triple(title, left, right))
    }

    override fun chooseDataFile(startIn: Path): Path? = chosen

    override fun showError(message: String) {
        errors.add(message)
    }

    override fun log(line: String) {
        log.add(line)
    }
}

fun until(what: String, condition: () -> Boolean) {
    val start = System.currentTimeMillis()
    while (!condition()) {
        if (System.currentTimeMillis() - start > 5_000) throw AssertionError("timed out waiting for $what")
        Thread.sleep(10)
    }
}
