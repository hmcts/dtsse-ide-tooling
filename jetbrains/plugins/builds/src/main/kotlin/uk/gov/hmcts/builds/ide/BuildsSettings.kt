package uk.gov.hmcts.builds.ide

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.util.messages.Topic
import uk.gov.hmcts.builds.core.DEFAULT_JENKINS_URL
import uk.gov.hmcts.builds.core.DEFAULT_PROMPT_TEMPLATE

@Service(Service.Level.APP)
@State(name = "HmctsBuildsSettings", storages = [Storage("hmctsBuilds.xml")])
class BuildsSettings : PersistentStateComponent<BuildsSettings.State> {
    class State {
        /** Product to Jenkins view name, for products whose view is not named after them. */
        var productViews: MutableMap<String, String> = LinkedHashMap()
        var refreshSeconds: Int = 60
        var prAlertsEnabled: Boolean = true

        /** `workspace` or `all`. */
        var prAlertsScope: String = SCOPE_WORKSPACE
        var investigateCommand: String = "hai"
        var investigatePromptTemplate: String = DEFAULT_PROMPT_TEMPLATE

        /** Not secret; the username and token live in the password safe. */
        var jenkinsUrl: String = DEFAULT_JENKINS_URL
    }

    private var current = State()

    override fun getState(): State = current

    override fun loadState(state: State) {
        current = state
    }

    val refreshMs: Long get() = maxOf(MIN_REFRESH_SECONDS, current.refreshSeconds) * 1000L

    fun notifyChanged() {
        ApplicationManager.getApplication().messageBus.syncPublisher(CHANGED).settingsChanged()
    }

    fun interface Listener {
        fun settingsChanged()
    }

    companion object {
        const val SCOPE_WORKSPACE = "workspace"
        const val SCOPE_ALL = "all"
        const val MIN_REFRESH_SECONDS = 10

        @Topic.AppLevel
        val CHANGED: Topic<Listener> = Topic.create("HMCTS Builds settings", Listener::class.java)

        fun getInstance(): BuildsSettings = service()
    }
}
