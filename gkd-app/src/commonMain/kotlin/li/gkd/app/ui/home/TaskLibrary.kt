package li.gkd.app.ui.home

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import li.gkd.app.agent.AgentCapability
import li.gkd.app.settings.FileSettingsStorage
import li.gkd.app.settings.SettingsStorage
import li.gkd.app.storage.appStorage

class TaskLibrary(private val storage: () -> SettingsStorage = { FileSettingsStorage(appStorage().privateStore) }) {
    private val format = Json { encodeDefaults = true }
    private val lock = Mutex()
    private val filename = "agent-shortcuts.json"
    val shortcuts: StateFlow<List<TaskDraft>>
        field = MutableStateFlow(emptyList<TaskDraft>())
    val failed: StateFlow<Boolean>
        field = MutableStateFlow(false)

    suspend fun load() = change { it }

    suspend fun add(task: TaskDraft) {
        require(task.valid)
        change { listOf(task) + (it - task) }
    }

    suspend fun remove(task: TaskDraft) = change { it - task }

    private suspend fun change(update: (List<TaskDraft>) -> List<TaskDraft>) =
        withContext(Dispatchers.IO) {
            lock.withLock {
                try {
                    val files = storage()
                    val saved = files.read(filename)?.let { raw ->
                        // Previous versions omitted OBSERVE when encoding default values.
                        Json.parseToJsonElement(raw).jsonArray.map { entry ->
                            val fields = entry.jsonObject
                            val oldDefault = "level" to JsonPrimitive(AgentCapability.OBSERVE.name)
                            Json.decodeFromJsonElement<TaskDraft>(
                                if ("level" in fields) fields else JsonObject(fields + oldDefault)
                            )
                        }
                     }.orEmpty()
                    val next = update(saved)
                    if (next != saved) files.writeAtomically(filename, format.encodeToString(next))
                    shortcuts.value = next
                    failed.value = false
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    failed.value = true
                }
            }
        }
}
