package li.gkd.app.agent

import li.gkd.app.agent.harness.AgentTask
import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceTaskTest {
    private fun actions(capability: AgentCapability): Set<AgentAction.Type> =
        AgentRequest("查看蓝牙", setOf("com.android.settings"), capability = capability)
            .deviceTask()
            .actions

    @Test
    fun capabilityLevelsMapToDeviceActions() {
        assertEquals(setOf(AgentAction.Type.WAIT), actions(AgentCapability.OBSERVE))
        assertEquals(
            setOf(
                AgentAction.Type.WAIT,
                AgentAction.Type.CLICK,
                AgentAction.Type.SWIPE,
                AgentAction.Type.BACK,
                AgentAction.Type.OPEN_APP,
            ),
            actions(AgentCapability.INTERACT),
        )
        assertEquals(AgentAction.Type.values().toSet(), actions(AgentCapability.FULL))
    }

    @Test
    fun requestLimitsReachTheTask() {
        val task: AgentTask =
            AgentRequest(
                    "查看蓝牙",
                    setOf("com.android.settings"),
                    maxSteps = 12,
                    timeoutMillis = 60_000,
                )
                .deviceTask()
        assertEquals("查看蓝牙", task.goal)
        assertEquals(12, task.maxSteps)
        assertEquals(60_000L, task.timeoutMillis)
    }
}
