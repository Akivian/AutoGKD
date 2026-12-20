package li.gkd.app.agent

import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

class AgentRunControllerTest {
    private val request = AgentRequest("click", "li.gkd.a11y.fixture")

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
