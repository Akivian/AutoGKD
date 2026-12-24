package li.gkd.app.ui.home

import li.gkd.app.model.AppInventory
import li.gkd.app.platform.PlatformResult

data class AgentAppOption(val id: String, val name: String)

expect fun launchableAgentApps(inventory: AppInventory): PlatformResult<List<AgentAppOption>>
