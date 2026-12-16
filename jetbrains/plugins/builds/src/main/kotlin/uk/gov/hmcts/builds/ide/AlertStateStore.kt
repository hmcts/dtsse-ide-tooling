package uk.gov.hmcts.builds.ide

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.components.service
import uk.gov.hmcts.builds.core.AlertState

/** Remembers which PR builds were already reported, so a restart never replays them. */
@Service(Service.Level.APP)
@State(name = "HmctsBuildsAlertState", storages = [Storage(StoragePathMacros.NON_ROAMABLE_FILE)])
class AlertStateStore : PersistentStateComponent<AlertStateStore.State> {
    class State {
        var json: String = ""
    }

    private var current = State()

    override fun getState(): State = current

    override fun loadState(state: State) {
        current = state
    }

    @Synchronized
    fun read(): AlertState = AlertState.fromJson(current.json.ifEmpty { null })

    @Synchronized
    fun write(state: AlertState) {
        current.json = state.toJson()
    }

    companion object {
        fun getInstance(): AlertStateStore = service()
    }
}
