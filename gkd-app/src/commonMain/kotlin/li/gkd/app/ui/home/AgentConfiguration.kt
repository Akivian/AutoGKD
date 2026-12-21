package li.gkd.app.ui.home

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import li.gkd.app.agent.AgentHost
import li.gkd.app.agent.AgentSettings
import li.gkd.app.platform.PlatformResult

enum class ConfigStatus { UNAVAILABLE, LOADING, READY, LOAD_ERROR, SAVING, SAVED, SAVE_ERROR, TESTING, CONNECTED, TEST_ERROR }

data class ConfigState(val status: ConfigStatus, val settings: AgentSettings? = null) {
    val busy get() = status in listOf(ConfigStatus.LOADING, ConfigStatus.SAVING, ConfigStatus.TESTING)
}

class AgentConfiguration(
    capability: PlatformResult<AgentHost>,
    val ownPackage: String,
    private val scope: CoroutineScope,
) {
    private val host = (capability as? PlatformResult.Success)?.value
    val runs = when (capability) {
        PlatformResult.Unsupported -> PlatformResult.Unsupported
        is PlatformResult.Success -> PlatformResult.Success(capability.value.runs)
    }
    val state: StateFlow<ConfigState>
        field = MutableStateFlow(ConfigState(ConfigStatus.UNAVAILABLE))

    init { reload() }

    private fun perform(status: ConfigStatus, failure: ConfigStatus, action: suspend AgentHost.() -> ConfigState) {
        val service = host ?: return
        val old = state.value
        if (old.busy || !state.compareAndSet(old, old.copy(status = status))) return
        scope.launch {
            state.value = try {
                service.action()
            } catch (cancelled: CancellationException) {
                state.value = old
                throw cancelled
            } catch (_: Exception) {
                old.copy(status = failure)
            }
        }
    }

    fun reload() = perform(ConfigStatus.LOADING, ConfigStatus.LOAD_ERROR) {
        val saved = load()
        ConfigState(ConfigStatus.READY, saved?.copy(allowedPackages = saved.allowedPackages - ownPackage))
    }

    fun save(value: AgentSettings, key: String) {
        if (key.isBlank() || value.model.isBlank() || value.baseUrl.isBlank() ||
            ownPackage in value.allowedPackages || value.allowedPackages.any { it.isBlank() }) return
        val snapshot = value.copy(allowedPackages = value.allowedPackages.toSet())
        perform(ConfigStatus.SAVING, ConfigStatus.SAVE_ERROR) {
            save(snapshot, key)
            ConfigState(ConfigStatus.SAVED, snapshot)
        }
    }

    fun test() {
        val saved = state.value.settings?.takeIf { it.consent } ?: return
        perform(ConfigStatus.TESTING, ConfigStatus.TEST_ERROR) {
            ConfigState(if (testConnection()) ConfigStatus.CONNECTED else ConfigStatus.TEST_ERROR, saved)
        }
    }
}
