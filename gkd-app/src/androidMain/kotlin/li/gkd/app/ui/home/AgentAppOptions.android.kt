package li.gkd.app.ui.home

import li.gkd.app.agent.AgentAppDiscovery
import li.gkd.app.app
import li.gkd.app.model.AppInventory
import li.gkd.app.platform.PlatformResult

actual fun launchableAgentApps(inventory: AppInventory): PlatformResult<List<AgentAppOption>> =
    PlatformResult.Success(
        AgentAppDiscovery.candidates(inventory, app).map { AgentAppOption(it.packageName, it.label) }
    )
