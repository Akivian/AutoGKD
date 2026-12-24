package li.gkd.app.ui.home

import li.gkd.app.agent.AgentHost
import li.gkd.app.platform.PlatformResult

expect fun agentHost(): PlatformResult<AgentHost>
