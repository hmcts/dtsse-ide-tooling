package uk.gov.hmcts.notify.core

import uk.gov.hmcts.notify.tools.KeyStore
import uk.gov.hmcts.notify.tools.NotifyClient
import uk.gov.hmcts.notify.tools.NotifyProduct
import uk.gov.hmcts.notify.tools.NotifyTemplate
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException

/** Points the plugin at another Notify API, such as a local stand-in. */
const val NOTIFY_URL_ENV = "HMCTS_NOTIFY_URL"

fun notifyApiOverride(): String? = System.getenv(NOTIFY_URL_ENV)?.trim()?.takeIf { it.isNotEmpty() }

private fun listId(product: NotifyProduct) = "${product.vault}/${product.secret}"

/**
 * Shared by the side view and the editor panels: one key read and one template list per product.
 * Panels ask for a client on every request, so forgetting the keys reaches them too.
 *
 * Calls block while a key is read or Notify answers, so make them off the event dispatch thread.
 */
class NotifyService(
    val keys: KeyStore = KeyStore(),
    private val products: () -> List<NotifyProduct>,
    private val apiOverride: () -> String? = ::notifyApiOverride,
    private val createClient: (key: String) -> NotifyClient = { NotifyClient(it, apiOverride()) },
) {
    private val lock = Any()
    private val templateLists = HashMap<String, CompletableFuture<List<NotifyTemplate>>>()
    private val loadedLists = HashMap<String, List<NotifyTemplate>>()

    fun products(): List<NotifyProduct> = products.invoke()

    fun product(id: String): NotifyProduct? = products().firstOrNull { it.id == id }

    fun client(product: NotifyProduct): NotifyClient = createClient(keys.get(product.vault, product.secret))

    /** The product's templates; callers asking while a load is under way share it, unless [refresh] starts another. */
    fun templates(product: NotifyProduct, refresh: Boolean = false): List<NotifyTemplate> {
        val id = listId(product)
        val mine = CompletableFuture<List<NotifyTemplate>>()
        val existing =
            synchronized(lock) {
                val found = if (refresh) null else templateLists[id]
                if (found == null) templateLists[id] = mine
                found
            }
        if (existing != null) {
            try {
                return existing.get()
            } catch (e: ExecutionException) {
                throw e.cause ?: e
            }
        }
        try {
            val templates = client(product).listTemplates()
            synchronized(lock) { if (templateLists[id] === mine) loadedLists[id] = templates }
            mine.complete(templates)
            return templates
        } catch (e: Throwable) {
            synchronized(lock) { if (templateLists[id] === mine) templateLists.remove(id) }
            mine.completeExceptionally(e)
            throw e
        }
    }

    /** The template from a list already loaded, without waiting for one. */
    fun loadedTemplate(product: NotifyProduct, templateId: String): NotifyTemplate? =
        synchronized(lock) { loadedLists[listId(product)] }?.firstOrNull { it.id == templateId }

    fun forgetKeys() {
        keys.forget()
        synchronized(lock) {
            templateLists.clear()
            loadedLists.clear()
        }
    }
}
