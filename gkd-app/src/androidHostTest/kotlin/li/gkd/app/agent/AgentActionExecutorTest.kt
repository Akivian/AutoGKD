package li.gkd.app.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentActionExecutorTest {
    @Test
    fun validActionsReachBackendAndWaitCompletesLocally() = runBlocking {
        val dispatched = mutableListOf<AgentAction>()
        val executor = AgentActionExecutor {
            dispatched.add(it)
            AgentActionResult.success()
        }
        val actions = listOf(
            AgentAction.click("obs-1", "n1"),
            AgentAction.longPress("obs-1", "n2"),
            AgentAction.input("obs-1", "n3", "中文 text"),
            AgentAction.input("obs-1", "n3", ""),
            AgentAction.back(),
            AgentAction.swipe(20, 500, 20, 100, 300),
            AgentAction.openApp("设置"),
        )
        actions.forEach { assertTrue(executor.execute(it).isSuccess) }
        assertEquals(actions, dispatched)
        assertTrue(executor.execute(AgentAction.waitFor(1)).isSuccess)
        assertEquals(actions, dispatched)
    }

    @Test
    fun malformedActionsDoNotDispatch() = runBlocking {
        var count = 0
        val executor = AgentActionExecutor {
            count++
            AgentActionResult.success()
        }
        val invalid = listOf(
            null,
            AgentAction.click("", "n1"),
            AgentAction.longPress("obs", " "),
            AgentAction.input("obs", "n1", null),
            AgentAction.swipe(-1, 2, 3, 4, 100),
            AgentAction.swipe(1, 2, 1, 2, 100),
            AgentAction.swipe(1, 2, 3, 4, 0),
            AgentAction.swipe(1, 2, 3, 4, 10_001),
            AgentAction.waitFor(-1),
            AgentAction.waitFor(60_001),
            AgentAction.openApp(" "),
        )
        invalid.forEach {
            val result = executor.execute(it)
            assertEquals(AgentActionResult.Code.INVALID_ARGUMENT, result.code)
            assertFalse(result.isSuccess)
        }
        assertEquals(0, count)
    }

    @Test
    fun failuresPreserveCodesAndUnexpectedExceptionsAreNormalized() = runBlocking {
        for (code in listOf(
            AgentActionResult.Code.NODE_NOT_FOUND,
            AgentActionResult.Code.STALE_NODE,
            AgentActionResult.Code.BUSY,
            AgentActionResult.Code.SERVICE_UNAVAILABLE,
            AgentActionResult.Code.ACTION_REJECTED,
        )) {
            val executor = AgentActionExecutor {
                AgentActionResult.failure(code, "device failure")
            }
            val result = executor.execute(AgentAction.click("obs", "n1"))
            assertEquals(code, result.code)
            assertEquals("device failure", result.message)
            assertTrue(result.elapsedMillis >= 0)
        }
        val denied = AgentActionExecutor { throw SecurityException("permission") }
        assertEquals(AgentActionResult.Code.PERMISSION_DENIED, denied.execute(AgentAction.back()).code)
        val failed = AgentActionExecutor { throw IllegalArgumentException("invalid platform state") }
        assertEquals(AgentActionResult.Code.EXECUTION_ERROR, failed.execute(AgentAction.back()).code)
    }

    @Test
    fun waitCanBeCancelledAndBackendCancellationPropagates() = runBlocking {
        var completed = false
        val executor = AgentActionExecutor { error("Wait must not interact with the device") }
        val pending = launch(start = CoroutineStart.UNDISPATCHED) {
            executor.execute(AgentAction.waitFor(60_000))
            completed = true
        }
        pending.cancelAndJoin()
        assertFalse(completed)

        val cancelling = AgentActionExecutor { throw CancellationException("agent stopped") }
        try {
            cancelling.execute(AgentAction.back())
            error("Cancellation must propagate to runtime")
        } catch (error: CancellationException) {
            assertEquals("agent stopped", error.message)
        }
    }

    @Test
    fun packageMappingUsesExplicitAliasesAndExactPackageIds() {
        val packages = AgentAppPackages(mapOf("测试应用" to "org.example.test"))
        assertEquals("com.android.settings", packages.resolve("设置"))
        assertEquals("com.android.settings", packages.resolve(" SETTINGS "))
        assertEquals("org.example.test", packages.resolve("测试应用"))
        assertEquals("com.example.app", packages.resolve("com.example.app"))
        assertNull(packages.resolve("不存在的应用"))
        assertNull(packages.resolve("com..bad"))
    }

    @Test
    fun swipeRejectsCoordinatesAtOrOutsideScreenEdges() {
        assertTrue(AndroidAgentActions.swipeInsideScreen(
            AgentAction.swipe(0, 0, 99, 199, 100), 100, 200,
        ))
        assertFalse(AndroidAgentActions.swipeInsideScreen(
            AgentAction.swipe(100, 0, 99, 199, 100), 100, 200,
        ))
        assertFalse(AndroidAgentActions.swipeInsideScreen(
            AgentAction.swipe(0, 0, 99, 200, 100), 100, 200,
        ))
    }
}
