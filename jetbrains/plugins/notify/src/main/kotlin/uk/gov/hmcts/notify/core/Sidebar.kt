package uk.gov.hmcts.notify.core

import uk.gov.hmcts.notify.tools.NotifyProduct
import java.util.concurrent.Executor

/** What the side view needs from the IDE around it. */
interface PickerEnvironment {
    /** Sends [json] to the side view's webview. */
    fun post(json: String)

    fun showError(message: String)

    fun log(line: String)
}

/** Where the chosen product is remembered between sessions. */
interface SelectionStore {
    var selected: String?
}

/** The side view: choose a product, then one of its templates to open in an editor panel. */
class NotifySidebar(
    private val service: NotifyService,
    private val panels: NotifyPanels,
    private val store: SelectionStore,
    private val env: PickerEnvironment,
    private val pool: Executor,
    private val apiOverride: () -> String? = ::notifyApiOverride,
) {
    private val lock = Any()
    private var selected: String? = null

    /** The product whose templates were last loaded, to tell whether a settings change moved its key. */
    private var loaded: NotifyProduct? = null
    private var load = 0

    @Volatile private var disposed = false

    fun dispose() {
        disposed = true
    }

    private fun post(json: String) {
        if (!disposed) env.post(json)
    }

    /** Handles a message from the webview; [json] is its text. */
    fun receive(json: String) {
        val message = parsePickerMessage(json) ?: return
        pool.execute { handleSafely(message) }
    }

    /** Reloads the selected product's templates from Notify. */
    fun refresh() = loadTemplates(refresh = true)

    fun forgetKey() {
        service.forgetKeys()
        post(PickerMessages.status("Forgot the Notify API keys; they are read from Key Vault again when next needed."))
    }

    /** Opens a template in an editor panel, selecting its product in the view. The panel fetches the template itself. */
    fun openTemplate(productId: String, templateId: String) {
        val product = requireProduct(productId)
        if (synchronized(lock) { selected } != productId) {
            pool.execute {
                try {
                    select(productId)
                } catch (e: Throwable) {
                    env.log("Couldn't select $productId: ${errorMessage(e)}")
                }
            }
        }
        panels.open(product, TemplateRef(templateId, service.loadedTemplate(product, templateId)?.name ?: templateId))
    }

    /** Lists the products again, and loads the selected one's templates if its key moved. Call when the setting changes. */
    fun productsChanged() {
        postProducts()
        val current = synchronized(lock) { selected }?.let(service::product) ?: return
        val last = synchronized(lock) { loaded }
        if (current.vault != last?.vault || current.secret != last.secret) loadTemplates(refresh = false)
    }

    private fun handleSafely(message: PickerToHost) {
        try {
            handle(message)
        } catch (e: Throwable) {
            env.log("Couldn't handle \"$message\": ${errorMessage(e)}")
            env.showError("GOV.UK Notify Templates: ${errorMessage(e)}")
        }
    }

    private fun handle(message: PickerToHost) {
        when (message) {
            PickerToHost.Ready -> {
                val current =
                    synchronized(lock) {
                        if (selected == null) selected = store.selected
                        selected
                    }
                postProducts()
                if (current != null) loadTemplates(refresh = false)
            }
            is PickerToHost.SelectProduct -> select(message.product)
            PickerToHost.Refresh -> refresh()
            is PickerToHost.OpenTemplate -> {
                val current = synchronized(lock) { selected } ?: return
                openTemplate(current, message.template)
            }
        }
    }

    private fun postProducts() {
        val products = service.products()
        val current =
            synchronized(lock) {
                if (selected != null && products.none { it.id == selected }) selected = null
                selected
            }
        post(PickerMessages.init(products, current))
    }

    private fun select(productId: String) {
        requireProduct(productId)
        synchronized(lock) { selected = productId }
        store.selected = productId
        loadTemplates(refresh = false)
    }

    private fun requireProduct(id: String): NotifyProduct =
        service.product(id) ?: throw IllegalStateException("No Notify product \"$id\": check the products setting.")

    private fun loadTemplates(refresh: Boolean) {
        val product = synchronized(lock) { selected }?.let(service::product) ?: return
        val mine =
            synchronized(lock) {
                loaded = product
                ++load
            }
        fun stale() = synchronized(lock) { mine != load }
        val cached = service.keys.has(product.vault, product.secret)
        post(
            PickerMessages.loading(
                product.id,
                if (cached) "Loading templates from GOV.UK Notify…" else "Reading the API key from ${product.vault}…",
            ),
        )
        try {
            val templates = service.templates(product, refresh)
            if (stale()) return
            val summaries = templates.map { TemplateSummary(it.id, it.name, it.type) }
            val count = "${summaries.size} template${if (summaries.size == 1) "" else "s"}"
            val override = apiOverride()
            val suffix = if (override != null) " Using the Notify API at $override, set by $NOTIFY_URL_ENV." else ""
            post(
                PickerMessages.templates(
                    product.id,
                    summaries,
                    "$count. Key from ${product.vault}/${product.secret}, kept in memory for this session.$suffix",
                ),
            )
        } catch (e: Throwable) {
            if (stale()) return
            env.log("Couldn't load Notify templates for ${product.label}: ${errorMessage(e)}")
            post(PickerMessages.error(product.id, errorMessage(e)))
        }
    }
}
