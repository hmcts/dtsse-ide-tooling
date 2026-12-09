package uk.gov.hmcts.notify.ide

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.util.messages.Topic
import kotlinx.serialization.json.JsonElement
import uk.gov.hmcts.notify.core.SelectionStore
import uk.gov.hmcts.ide.common.JsonTree

@Service(Service.Level.APP)
@State(name = "HmctsNotifySettings", storages = [Storage("hmctsNotify.xml")])
class NotifySettings : PersistentStateComponent<NotifySettings.State>, SelectionStore {
    class State {
        /** A JSON array of products to add to the built-in list, or to replace a built-in entry with the same `id`. */
        var products: String = ""

        /** The product chosen in the side view, remembered between sessions. */
        var selectedProduct: String? = null
    }

    private var current = State()

    override fun getState(): State = current

    override fun loadState(state: State) {
        current = state
    }

    override var selected: String?
        get() = current.selectedProduct
        set(value) {
            current.selectedProduct = value
        }

    /** The products setting as JSON, or null while it is blank or isn't valid JSON. */
    fun productEntries(): JsonElement? = current.products.takeIf { it.isNotBlank() }?.let(JsonTree::parse)

    fun notifyChanged() {
        ApplicationManager.getApplication().messageBus.syncPublisher(CHANGED).settingsChanged()
    }

    fun interface Listener {
        fun settingsChanged()
    }

    companion object {
        @Topic.AppLevel
        val CHANGED: Topic<Listener> = Topic.create("GOV.UK Notify Templates settings", Listener::class.java)

        fun getInstance(): NotifySettings = service()
    }
}
