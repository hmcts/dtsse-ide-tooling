package uk.gov.hmcts.templatepreview.ide

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.util.messages.Topic
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.SerializationException
import uk.gov.hmcts.templatepreview.core.library.DEFAULT_LIBRARIES_JSON

@Service(Service.Level.APP)
@State(name = "HmctsTemplatePreviewSettings", storages = [Storage("hmctsTemplatePreview.xml")])
class TemplatePreviewSettings : PersistentStateComponent<TemplatePreviewSettings.State> {
    class State {
        /** The `templateLibraries` setting as JSON text, in the shape the VS Code extension reads. */
        var templateLibraries: String = DEFAULT_LIBRARIES_JSON
    }

    private var current = State()

    override fun getState(): State = current

    override fun loadState(state: State) {
        current = state
    }

    /** The libraries as JSON; text that isn't JSON comes back as a string, which the model reports and lists nothing for. */
    fun librariesJson(): JsonElement =
        try {
            Json.parseToJsonElement(current.templateLibraries)
        } catch (_: SerializationException) {
            JsonPrimitive(current.templateLibraries)
        }

    fun notifyChanged() {
        ApplicationManager.getApplication().messageBus.syncPublisher(CHANGED).settingsChanged()
    }

    fun interface Listener {
        fun settingsChanged()
    }

    companion object {
        @Topic.AppLevel
        val CHANGED: Topic<Listener> = Topic.create("HMCTS Template Preview settings", Listener::class.java)

        fun getInstance(): TemplatePreviewSettings = service()
    }
}
