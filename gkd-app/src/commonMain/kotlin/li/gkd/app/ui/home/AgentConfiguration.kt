package li.gkd.app.ui.home

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.runningFold
import li.gkd.app.app.AppCatalogState
import li.gkd.app.model.AppInventory
import kotlinx.coroutines.withContext
import li.gkd.app.app.AppInfoRepository
import li.gkd.app.state.Loadable
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import li.gkd.app.agent.AgentCapability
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

    val candidates = agentCandidates(AppInfoRepository.state) { inventory ->
        withContext(Dispatchers.IO) { launchableAgentApps(inventory) }
    }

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
        if (key.isBlank() || value.model.isBlank() || value.baseUrl.isBlank() || value.capability == AgentCapability.OBSERVE ||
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

private typealias Candidates = Loadable<PlatformResult<List<AgentAppOption>>>

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
fun agentCandidates(
    catalog: Flow<AppCatalogState>,
    discover: suspend (AppInventory) -> PlatformResult<List<AgentAppOption>>,
): Flow<Loadable<PlatformResult<List<AgentAppOption>>>> =
    catalog.map { state ->
        val inventory = state.snapshot?.inventory
        inventory to state.failure.takeIf { inventory == null }
    }.distinctUntilChanged().mapLatest { (inventory, error) ->
        when {
            inventory == null && error != null -> Loadable.Failure(error)
            inventory == null -> Loadable.Loading
            else -> try {
                Loadable.Ready(discover(inventory))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Loadable.Failure(failure)
            }
        }
    }.runningFold<Candidates, Candidates>(
        Loadable.Loading
    ) { previous, next ->
        if (previous is Loadable.Ready && next !is Loadable.Ready) previous else next
    }.distinctUntilChanged()
