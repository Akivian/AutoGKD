@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package li.gkd.app.agent

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import kotlin.test.*
import li.gkd.app.ui.home.AGENT_FIXTURE
import li.gkd.app.ui.home.AgentHeading

class AgentHeadingTest {
    @Test
    fun releaseAfterReplacementDoesNotStopNextRun() {
        val snapshot = AgentSnapshot("old", AgentRequest("task", AGENT_FIXTURE), AgentProgress())
        val current = androidx.compose.runtime.mutableStateOf(snapshot)
        val stopped = mutableListOf<String>()
        val scene = ImageComposeScene(320, 96, density = Density(1f, 1.35f)) {
            MaterialTheme {
                AgentHeading("AutoGKD", AgentRunState.Running(current.value), { stopped.add(it) }) {}
            }
        }
        try {
            val point = Offset(260f, 32f)
            scene.render().close()
            scene.sendPointerEvent(PointerEventType.Press, point)
            current.value = snapshot.copy(runId = "new")
            scene.render().close()
            scene.sendPointerEvent(PointerEventType.Release, point)
            scene.render().close()
            assertTrue(stopped.isEmpty(), stopped.toString())
            scene.sendPointerEvent(PointerEventType.Press, point)
            scene.sendPointerEvent(PointerEventType.Release, point)
            scene.render().close()
            assertEquals(listOf("new"), stopped)
        } finally {
            scene.close()
        }
    }


    @Test
    fun narrowHeaderKeepsStopReachableAndRestoresActions() {
        val snapshot = AgentSnapshot("shown", AgentRequest("long ".repeat(100), AGENT_FIXTURE), AgentProgress())
        val states = listOf(
            AgentRunState.Idle,
            AgentRunState.Running(snapshot),
            AgentRunState.Stopping(snapshot),
            AgentRunState.Finished(snapshot, AgentEnd.CANCELLED, null),
        )
        for (state in states) {
            var idleAction = false
            val stopped = mutableListOf<String>()
            val scene = ImageComposeScene(320, 96, density = Density(1f, 1.35f)) {
                MaterialTheme {
                    AgentHeading("AutoGKD ".repeat(10), state, { stopped.add(it) }) {
                        SideEffect { idleAction = true }
                    }
                }
            }
            try {
                scene.render().close()
                val point = Offset(260f, 32f)
                scene.sendPointerEvent(PointerEventType.Press, point)
                scene.sendPointerEvent(PointerEventType.Release, point)
                scene.render().close()
                assertEquals(state is AgentRunState.Idle || state is AgentRunState.Finished, idleAction)
                assertEquals(if (state is AgentRunState.Running) listOf("shown") else emptyList(), stopped)
            } finally {
                scene.close()
            }
        }
    }
}
