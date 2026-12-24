package li.gkd.app.ui.home

import li.gkd.app.model.AppInventory
import li.gkd.app.platform.PlatformResult

actual fun launchableAgentApps(inventory: AppInventory): PlatformResult<List<AgentAppOption>> =
    PlatformResult.Unsupported
