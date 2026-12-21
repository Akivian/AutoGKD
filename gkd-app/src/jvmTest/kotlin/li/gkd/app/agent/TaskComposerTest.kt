package li.gkd.app.agent

import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import li.gkd.app.platform.PlatformResult
import li.gkd.app.ui.home.*

const val AGENT_FIXTURE = "li.gkd.a11y.fixture"
private val grant = AgentSettings("https://example.org", "test", setOf(AGENT_FIXTURE), consent = true)
private fun scoped(goal: String, steps: String = "30", seconds: String = "300") =
    TaskDraft(goal, steps, seconds, grant.allowedPackages, grant.capability)

class TaskComposerTest {
    @Test
    fun stoppingKeepsLateUsageAndRetryRequiresConfirmation() = runBlocking {
        withTimeout(5_000) {
            val release = CompletableDeferred<Unit>()
            val runs = AgentRunController(this, { null }) { _, report ->
                try {
                    report(AgentProgress(AgentPhase.EXECUTING))
                    awaitCancellation()
                } finally {
                    report(AgentProgress(AgentPhase.EXECUTING, steps = 1, promptTokens = 42))
                    withContext(NonCancellable) { release.await() }
                }
            }
            val composer = TaskComposer(PlatformResult.Success(runs)) { grant }
            val draft = scoped("test", "7", "12")
            fun submit() = (composer.submit() as PlatformResult.Success).value
            composer.edit(draft)
            val id = assertIs<AgentStart.Accepted>(submit()).runId
            try {
                yield()
                composer.edit(draft)
                assertEquals(AgentStart.Busy, submit())
                composer.stop(id)
                yield()
                val stopping = assertIs<AgentRunState.Stopping>(runs.state.value)
                assertEquals(42L, stopping.snapshot.progress.promptTokens)
                assertNull(stopping.snapshot.progress.completionTokens)
                assertEquals(AgentStart.Busy, submit())
                assertFalse(composer.restoreFinished(id))
            } finally {
                release.complete(Unit)
            }
            val result = runs.state.first { it is AgentRunState.Finished }
            assertEquals(AgentEnd.CANCELLED, assertIs<AgentRunState.Finished>(result).end)
            composer.edit(TaskDraft())
            assertFalse(composer.restoreFinished("stale"))
            assertTrue(composer.restoreFinished(id))
            assertEquals(draft, composer.draft.value)
            assertSame(result, runs.state.value)
            val next = assertIs<AgentStart.Accepted>(submit())
            composer.stop(id)
            assertEquals(next.runId, assertIs<AgentRunState.Running>(runs.state.value).snapshot.runId)
            composer.stop(next.runId)
        }
    }

    @Test
    fun everyOutcomeHasDistinctFeedback() {
        val ends = AgentEnd.entries.map { it.labelResource() }
        assertEquals(ends.size, ends.toSet().size)
        val reasons = AgentStart.Reason.entries.map {
            assertNotNull(agentStartFeedback(PlatformResult.Success(AgentStart.Rejected(it))))
        }
        assertEquals(reasons.size, reasons.toSet().size)
        assertNotNull(agentStartFeedback(PlatformResult.Unsupported))
        assertNotNull(agentStartFeedback(PlatformResult.Success(AgentStart.Busy)))
    }

    @Test
    fun editableResultMustRoundTripWithoutChangingTargetOrLimits() {
        val original = AgentRequest("click", AGENT_FIXTURE, 7, 12000L)
        assertEquals(original, original.editableDraft()?.request())
        assertEquals(setOf("other"), original.copy(packageName = "other").editableDraft()?.packages)
        assertNull(original.copy(timeoutMillis = 12500L).editableDraft())
        assertNull(original.copy(maxSteps = 0).editableDraft())
    }

    @Test
    fun validatesBeforeDispatch() {
        assertNull(TaskDraft().request())
        assertNull(scoped("go", "0").request())
        assertNull(scoped("go", seconds = Long.MAX_VALUE.toString()).request())
        assertEquals(AgentRequest("go", "li.gkd.a11y.fixture"), scoped(" go ").request())
        assertEquals(PlatformResult.Unsupported, TaskComposer(PlatformResult.Unsupported) { null }.submit())
    }

    @Test
    fun busyPreservesDraftAndStaleStopCannotCancelNextTask() {
        val service = object : AgentRuns {
            override val state = MutableStateFlow<AgentRunState>(AgentRunState.Idle)
            var outcome: AgentStart = AgentStart.Busy
            var stops = 0
            override fun start(request: AgentRequest) = outcome
            override fun stop(runId: String) { stops++ }
        }
        val composer = TaskComposer(PlatformResult.Success(service)) { grant }
        val draft = scoped("go", "5")
        composer.edit(draft)
        assertEquals(PlatformResult.Success(AgentStart.Busy), composer.submit())
        assertEquals(draft, composer.draft.value)
        service.outcome = AgentStart.Accepted("next")
        composer.submit()
        assertEquals(draft.copy(goal = ""), composer.draft.value)
        val snapshot = AgentSnapshot("next", draft.request()!!, AgentProgress())
        service.state.value = AgentRunState.Running(snapshot)
        composer.stop("old")
        assertEquals(0, service.stops)
        composer.stop("next")
        service.state.value = AgentRunState.Stopping(snapshot)
        composer.stop("next")
        assertEquals(1, service.stops)
    }
}
