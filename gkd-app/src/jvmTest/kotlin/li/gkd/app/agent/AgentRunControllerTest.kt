package li.gkd.app.agent

import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

class AgentRunControllerTest {
    private val request = AgentRequest("click", "li.gkd.a11y.fixture")

    @Test
    fun taskMayOnlyNarrowSavedAccess() {
        val settings = AgentSettings("https://example.org", "model", setOf("a.app", "b.app"))
        val allowed = AgentRequest("read", setOf("b.app"), capability = AgentCapability.OBSERVE)
        assertTrue(settings.permits(allowed))
        assertFalse(settings.permits(allowed.copy(capability = AgentCapability.FULL)))
        assertFalse(settings.permits(allowed.copy(allowedPackages = setOf("b.app", "c.app"))))
    }

    @Test
    fun changingSelectionAfterStartCannotExpandRunningScope() = runBlocking {
        val selection = mutableSetOf("test.one", "test.two")
        val runs =
            AgentRunController(this, { null }) { input, _ ->
                assertEquals(setOf("test.one", "test.two"), input.allowedPackages)
                AgentOutcome(AgentEnd.MODEL_FINISHED)
            }
        assertIs<AgentStart.Rejected>(runs.start(AgentRequest("test", emptySet())))
        assertIs<AgentStart.Accepted>(runs.start(AgentRequest("test", selection)))
        selection.add("other.app")
        val end = runs.state.first { it is AgentRunState.Finished } as AgentRunState.Finished
        assertEquals(AgentEnd.MODEL_FINISHED, end.end)
        assertEquals(setOf("test.one", "test.two"), end.snapshot.request.allowedPackages)
    }

    @Test
    fun failedExecutionDoesNotCancelOwnerOrPoisonNextRun() = runBlocking {
        val runs =
            AgentRunController(this, { null }) { input, _ ->
                if (input == request) throw java.io.IOException("sensitive detail")
                AgentOutcome(AgentEnd.MODEL_FINISHED, "done")
            }
        runs.start(request)
        val failed = runs.state.first { it is AgentRunState.Finished } as AgentRunState.Finished
        assertEquals(AgentEnd.EXECUTION_ERROR, failed.end)
        assertNull(failed.answer)
        assertIs<AgentStart.Accepted>(runs.start(request.copy(goal = "retry")))
        val success = runs.state.first { it is AgentRunState.Finished } as AgentRunState.Finished
        assertEquals(AgentEnd.MODEL_FINISHED, success.end)
    }

    @Test
    fun stopDuringExecutionKeepsSlotUntilCleanupAndIgnoresOldId() = runBlocking {
        val cleaning = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val runs =
            AgentRunController(this, { null }) { _, report ->
                try {
                    report(AgentProgress(AgentPhase.THINKING))
                    awaitCancellation()
                } finally {
                    cleaning.complete(Unit)
                    withContext(NonCancellable) { release.await() }
                }
            }
        val id = assertIs<AgentStart.Accepted>(runs.start(request)).runId
        yield()
        assertEquals(
            AgentPhase.THINKING,
            assertIs<AgentRunState.Running>(runs.state.value).snapshot.progress.phase,
        )
        runs.stop(id)
        cleaning.await()
        assertEquals(AgentStart.Busy, runs.start(request))
        release.complete(Unit)
        runs.state.first { it is AgentRunState.Finished }
        assertEquals(AgentEnd.CANCELLED, assertIs<AgentRunState.Finished>(runs.state.value).end)
        val next = assertIs<AgentStart.Accepted>(runs.start(request))
        runs.stop(id)
        assertIs<AgentRunState.Running>(runs.state.value)
        runs.stop(next.runId)
        runs.state.first { it is AgentRunState.Finished }
        Unit
    }

    @Test
    fun refusalDoesNotStartAndDeadlineIsDistinctFromStop() = runBlocking {
        val runs =
            AgentRunController(
                this,
                {
                    if (it.goal == "blocked") AgentStart.Reason.MATCH_ENABLED else null
                },
            ) { _, _ ->
                awaitCancellation()
            }
        assertEquals(
            AgentStart.Rejected(AgentStart.Reason.MATCH_ENABLED),
            runs.start(request.copy(goal = "blocked")),
        )
        assertEquals(AgentRunState.Idle, runs.state.value)
        runs.start(request.copy(timeoutMillis = 20))
        val end = runs.state.first { it is AgentRunState.Finished }
        assertEquals(AgentEnd.TIMEOUT, assertIs<AgentRunState.Finished>(end).end)
    }
}
