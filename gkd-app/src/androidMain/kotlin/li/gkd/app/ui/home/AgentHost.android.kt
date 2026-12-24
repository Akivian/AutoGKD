package li.gkd.app.ui.home

import li.gkd.app.agent.AgentHost
import li.gkd.app.platform.PlatformResult
import li.gkd.app.agent.AndroidAgentHost

actual fun agentHost(): PlatformResult<AgentHost> = PlatformResult.Success(AndroidAgentHost)
