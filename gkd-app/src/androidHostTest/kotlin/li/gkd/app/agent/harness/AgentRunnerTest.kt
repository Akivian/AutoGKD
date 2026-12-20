package li.gkd.app.agent.harness

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import li.gkd.app.agent.AgentAction
import li.gkd.app.agent.AgentActionExecutor
import li.gkd.app.agent.AgentActionResult
import li.gkd.app.agent.AgentActionResult.Code
import li.gkd.app.agent.AgentEnd
import li.gkd.app.agent.AgentPhase
import li.gkd.app.agent.AgentProgress
import li.gkd.app.agent.AgentRequest
import li.gkd.app.agent.AgentRunController
import li.gkd.app.agent.AgentRunState
import li.gkd.app.agent.AgentStart
import li.gkd.app.agent.harness.AgentRunResult.End
import li.gkd.app.agent.harness.HarnessSession.Dispatch
import li.gkd.app.agent.harness.HarnessSession.Observation
import li.gkd.app.development.FixtureDecisionModel
import org.junit.Assert.*
import org.junit.Test

class AgentRunnerTest {
    private val task =
        AgentTask("Read version", setOf("test.app"), AgentAction.Type.entries.toSet())
    private val click = """{"action":"click","nodeId":"1"}"""
    private val finish = """{"action":"finish","answer":"16","evidence":"Android 16"}"""
    private val fail = """{"action":"fail","reason":"Unavailable"}"""

    @Test
    fun scriptedFixtureNeedsNewEvidenceAndNeverRepeatsClick() = runTest {
        val fixtureTask =
            AgentTask("Click once", task.packages, setOf(AgentAction.Type.CLICK), 1, 15000, 10)
        val ready =
            "app=test.app truncated=false\ntext \"Agent fixture ready\"\n[1] click \"Click target\""
        for ((after, end) in
            listOf(
                "text \"Clicked 1\"" to End.MODEL_FINISHED,
                ready to End.MODEL_FAILED,
                "text \"Clicked 2\"" to End.MODEL_FAILED,
            )) {
            val session = Session(listOf(ready, after), remainingSteps = fixtureTask.maxSteps)
            val result = AgentRunner(FixtureDecisionModel()).run(fixtureTask, session)
            assertEquals(end, result.end)
            assertEquals(2, session.reads)
            assertEquals("1", session.actions.single().nodeId)
        }
        val alreadyClicked =
            Session(
                listOf(ready.replace("Agent fixture ready", "Clicked 1")),
                remainingSteps = fixtureTask.maxSteps,
            )
        assertEquals(
            End.MODEL_FAILED,
            AgentRunner(FixtureDecisionModel()).run(fixtureTask, alreadyClicked).end,
        )
        assertTrue(alreadyClicked.actions.isEmpty())
    }

    @Test
    fun controllerPublishesSanitizedRetriesAndFinalUsage() = runTest {
        val replies = listOf("private invalid response", click, finish).iterator()
        val runner = AgentRunner { _, _ ->
            val text = replies.next()
            ModelReply("test", text, 4, if (text == click) null else 2, 0)
        }
        val session = Session(listOf("private screen", "next"))
        val runs =
            AgentRunController(this, { null }) { _, report ->
                runner.run(task, session, report).toOutcome()
            }
        assertTrue(runs.start(AgentRequest(task.goal, "test.app")) is AgentStart.Accepted)
        val result = runs.state.first { it is AgentRunState.Finished } as AgentRunState.Finished
        assertEquals(AgentEnd.MODEL_FINISHED, result.end)
        assertEquals("16", result.answer)
        val progress = result.snapshot.progress
        assertEquals(3, progress.modelCalls)
        assertEquals(1, progress.invalidDecisions)
        assertEquals(1, progress.steps)
        assertEquals(12L, progress.promptTokens)
        assertNull(progress.completionTokens)
        assertEquals(0L, progress.cachedTokens)
        assertFalse(progress.toString().contains("private"))
        assertTrue(progress.events.any { it.operation == "CLICK" && it.code == "SUCCESS" })
    }

    @Test
    fun stopDuringDispatchKeepsLateResultWithoutResuming() = runTest {
        lateinit var runs: AgentRunController
        lateinit var runId: String
        var afterReport: AgentRunState? = null
        val session = Session {
            // The device accepted the click before stop, then returned its result.
            runs.stop(runId)
            AgentActionResult.success()
        }
        val runner = AgentRunner { _, _ -> ModelReply("test", click) }
        runs =
            AgentRunController(this, { null }) { _, report ->
                runner
                    .run(task, session) { progress ->
                        report(progress)
                        if (progress.steps == 1) afterReport = runs.state.value
                    }
                    .toOutcome()
            }
        runId = (runs.start(AgentRequest(task.goal, "test.app")) as AgentStart.Accepted).runId
        val finished = runs.state.first { it is AgentRunState.Finished } as AgentRunState.Finished
        assertEquals(AgentEnd.CANCELLED, finished.end)
        assertEquals(1, finished.snapshot.progress.steps)
        val stopping = afterReport as AgentRunState.Stopping
        assertEquals(runId, stopping.snapshot.runId)
        assertEquals(1, stopping.snapshot.progress.steps)
        assertEquals(stopping.snapshot.progress.events, finished.snapshot.progress.events)
        val last = finished.snapshot.progress.events.last()
        assertEquals("CLICK", last.operation)
        assertEquals("SUCCESS", last.code)
        assertEquals(1, session.reads)
        assertEquals(1, session.actions.size)
    }

    @Test
    fun stopAtExecutionBoundaryPreventsDispatch() = runTest {
        val session = Session()
        val runner = AgentRunner { _, _ -> ModelReply("test", click) }
        lateinit var runs: AgentRunController
        runs =
            AgentRunController(this, { null }) { _, report ->
                runner
                    .run(task, session) {
                        report(it)
                        if (it.phase == AgentPhase.EXECUTING) {
                            runs.stop((runs.state.value as AgentRunState.Running).snapshot.runId)
                        }
                    }
                    .toOutcome()
            }
        runs.start(AgentRequest(task.goal, "test.app"))
        val result = runs.state.first { it is AgentRunState.Finished } as AgentRunState.Finished
        assertEquals(AgentEnd.CANCELLED, result.end)
        assertTrue(session.actions.isEmpty())
    }

    @Test
    fun deniedActionDoesNotCountAsExecutedOrPublishReason() = runTest {
        val runner = AgentRunner { _, _ -> ModelReply("test", click) }
        var progress = AgentProgress()
        val result = runner.run(task, Session().apply { denied = true }) { progress = it }
        assertEquals(AgentEnd.DISPATCH_DENIED, result.toOutcome().end)
        assertNull(result.toOutcome().answer)
        assertEquals(0, progress.steps)
        assertEquals("DENIED", progress.events.last().code)
    }

    private class Session(
        private val screens: List<String> = listOf("[1] Settings"),
        override var remainingSteps: Int = 30,
        private val pkg: String = "test.app",
        private val backend: (AgentAction) -> AgentActionResult = { AgentActionResult.success() },
    ) : HarnessSession {
        val actions = mutableListOf<AgentAction>()
        private val executor = AgentActionExecutor { backend(it) }
        var reads = 0
        var denied = false

        override suspend fun observe(): Observation {
            if (screens.isEmpty()) return Observation.Failed("No active window")
            val tree = screens.getOrElse(reads) { screens.last() }
            return Observation.Ready(
                HarnessObservation("obs-${++reads}", pkg, tree, setOf("1"), 20, 80, 520, 1080),
            )
        }

        override suspend fun dispatch(screen: HarnessObservation, action: AgentAction): Dispatch {
            if (denied) return Dispatch.Denied("Confirmation required")
            check(remainingSteps > 0)
            remainingSteps--
            actions.add(action)
            return Dispatch.Executed(executor.execute(action))
        }
    }

    @Test
    fun lastActionStillAllowsEvidenceAndMemoryDoesNotLeakAcrossRuns() = runTest {
        val prompts = mutableListOf<String>()
        val runner = AgentRunner { _, user ->
            prompts.add(user)
            ModelReply(
                "test",
                when (prompts.size) {
                    1 -> """{"action":"click","nodeId":"1","memory":"saved note"}"""
                    2 -> """{"action":"input","nodeId":"1","text":"private input"}"""
                    else -> finish
                },
            )
        }
        val session = Session(listOf("[1] old tree", "[1] edit", "Android 16"), 2)
        val result = runner.run(task, session)
        assertEquals(End.MODEL_FINISHED, result.end)
        assertEquals("Android 16", result.evidence)
        assertEquals(listOf("obs-1", "obs-2"), session.actions.map { it.observationId })
        assertEquals(3, session.reads)
        assertTrue(prompts[1].contains("saved note"))
        assertFalse(prompts[1].contains("old tree"))
        assertTrue(prompts[2].contains("remaining: 0"))
        assertFalse(prompts[2].contains("private input"))
        val second = runner.run(task, Session(listOf("Android 16")))
        assertTrue(second.steps.isEmpty())
        assertFalse(prompts.last().contains("saved note"))
        assertFalse(prompts.last().contains("SUCCESS"))
    }

    @Test
    fun correctionDoesNotReobserveOrDispatchInvalidActions() = runTest {
        val session = Session()
        val replies = listOf(" ", """{"action":"click","nodeId":"stale"}""", click, finish)
        var i = 0
        val result = AgentRunner { _, user ->
            if (i == 2) assertTrue(user.contains("Use a nodeId"))
            ModelReply("test", replies[i++], promptTokens = 12)
        }
            .run(task, session)
        assertEquals(End.MODEL_FINISHED, result.end)
        assertEquals(2, session.reads)
        assertEquals("obs-1", session.actions.single().observationId)
        assertEquals(listOf(1, 2, 3, 1), result.calls.map { it.attempt })
        assertEquals(48L, result.calls.sumOf { it.promptTokens!! })
        assertNull(result.calls.first().cachedTokens)
    }

    @Test
    fun persistentMalformedOutputStopsAfterTwoCorrections() = runTest {
        val session = Session()
        val result = AgentRunner { _, _ -> ModelReply("test", "{") }.run(task, session)
        assertEquals(End.INVALID_DECISION, result.end)
        assertEquals(3, result.calls.size)
        assertTrue(session.actions.isEmpty())
    }

    @Test
    fun directionUsesInsetBoundsAndEmptyInputIsValid() = runTest {
        val replies =
            listOf(
                    """{"action":"swipe","direction":"up"}""",
                    """{"action":"long_press","nodeId":"1"}""",
                    """{"action":"input","nodeId":"1","text":""}""",
                    """{"action":"open_app","appName":"test.app"}""",
                    """{"action":"back"}""",
                    """{"action":"wait","durationMillis":0}""",
                    fail,
                )
                .iterator()
        val session = Session()
        val result = AgentRunner { _, _ -> ModelReply("test", replies.next()) }.run(task, session)
        assertEquals(End.MODEL_FAILED, result.end)
        val swipe = session.actions.first()
        assertEquals(270, swipe.startX)
        assertEquals(879, swipe.startY)
        assertEquals(280, swipe.endY)
        assertEquals("obs-2", session.actions[1].observationId)
        assertEquals("", session.actions[2].text)
        assertEquals("test.app", session.actions[3].appName)
        assertEquals(AgentAction.Type.BACK, session.actions[4].type)
        assertEquals(6, result.steps.size)
    }

    @Test
    fun rejectsForgedIdsWrongTypesAndOutOfScopeActions() {
        val screen = HarnessObservation("id", "test.app", "", setOf("1"), 0, 0, 100, 100)
        val invalid =
            listOf(
                "null",
                "[]",
                "{}",
                """{"action":"back"} trailing""",
                """{"action":["back"]}""",
                """{"action":"click","nodeId":null}""",
                """{"action":"fail","action":"back"}""",
                """{"action":"click","nodeId":"stale","nodeId":"1"}""",
                """{"action":"back","observationId":"stale"}""",
                """{"action":"click","nodeId":1}""",
                """{"action":"wait","durationMillis":"10"}""",
                """{"action":"wait","durationMillis":60001}""",
                """{"action":"input","nodeId":"1"}""",
                """{"action":"open_app","appName":"other.app"}""",
                """{"action":"swipe","direction":"north"}""",
                """{"action":"finish","answer":"OK"}""",
                """{"action":"finish","answer":"OK","evidence":"\u3000"}""",
                """{"action":"unknown"}""",
                """{"action":"click","nodeId":"1","memory":"${"a".repeat(1025)}"}""",
            )
        for (raw in invalid) {
            assertThrows(IllegalArgumentException::class.java) {
                DecisionParser.parse(raw, screen, task)
            }
        }
        val restricted = AgentTask("read", task.packages, emptySet())
        assertThrows(IllegalArgumentException::class.java) {
            AgentTask("\u3000", task.packages, task.actions)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DecisionParser.parse(click, screen, restricted)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AgentTask("read", setOf("test.app", "settings"), task.actions)
        }
    }

    @Test
    fun exhaustedFourthUnchangedActionStillAllowsOnlyATerminalDecision() = runTest {
        for ((reply, end) in
            listOf(
                finish to End.MODEL_FINISHED,
                fail to End.MODEL_FAILED,
                click to End.STEP_LIMIT,
            )) {
            val session = Session(remainingSteps = 4)
            val result = AgentRunner { system, _ ->
                if (session.remainingSteps == 0) {
                    assertTrue(system.contains("Return finish or fail only"))
                    ModelReply("test", reply)
                } else ModelReply("test", click)
            }
                .run(task, session)
            assertEquals(end, result.end)
            assertEquals(4, session.actions.size)
            assertEquals(5, result.calls.size)
        }
    }

    @Test
    fun cancellationDuringRetryDelayPreventsAnotherSend() = runTest {
        val first = CompletableDeferred<Unit>()
        var calls = 0
        val job = launch {
            AgentRunner { _, _ ->
                    calls++
                    first.complete(Unit)
                    ModelReply("test", error = "HTTP 503", retryable = true)
                }
                .run(task, Session())
        }
        first.await()
        job.cancelAndJoin()
        assertEquals(1, calls)
    }

    @Test
    fun sameTargetOnChangedScreensIsProgressButFourthUnchangedAttemptStops() = runTest {
        val session = Session(listOf("A", "B", "C", "D", "E"))
        var warned = false
        val result = AgentRunner { _, prompt ->
            if (prompt.contains("Change strategy")) warned = true
            ModelReply("test", click)
        }
            .run(task, session)
        assertTrue(warned)
        assertEquals(End.NO_PROGRESS, result.end)
        assertEquals(8, result.steps.size)
    }

    @Test
    fun staleTargetAndUncertainResultAreReobservedWithoutAutomaticReplay() = runTest {
        for (code in listOf(Code.STALE_NODE, Code.EXECUTION_ERROR)) {
            val session = Session { AgentActionResult.failure(code, "failure") }
            val result = AgentRunner { _, prompt ->
                ModelReply("test", if (prompt.contains(code.name)) fail else click)
            }
                .run(task, session)
            assertEquals(End.MODEL_FAILED, result.end)
            assertEquals(2, session.reads)
            assertEquals(1, session.actions.size)
        }
    }

    @Test
    fun onlyRecentStepsReachModelWhileResultKeepsEveryDispatch() = runTest {
        val short = AgentTask("read", task.packages, task.actions, 30, 300_000, 1)
        val prompts = mutableListOf<String>()
        val replies = listOf(click, """{"action":"back","memory":"new value"}""", finish).iterator()
        val result = AgentRunner { _, user ->
            prompts.add(user)
            ModelReply("test", replies.next())
        }
            .run(short, Session())
        assertEquals(2, result.steps.size)
        assertTrue(prompts[1].contains("CLICK"))
        assertFalse(prompts[2].contains("CLICK"))
        assertTrue(prompts[2].contains("BACK"))
        assertTrue(prompts[2].contains("new value"))
    }

    @Test
    fun transportRetryDoesNotSpendCorrectionBudgetOrResetIt() = runTest {
        val replies =
            listOf(
                    ModelReply("test", "bad"),
                    ModelReply("test", error = "Network failure", retryable = true),
                    ModelReply("test", "{}"),
                    ModelReply("test", finish),
                )
                .iterator()
        val result = AgentRunner { _, _ -> replies.next() }.run(task, Session())
        assertEquals(End.MODEL_FINISHED, result.end)
        assertEquals(4, result.calls.size)
    }

    @Test
    fun terminalDeviceFailureKeepsTheFailedStepWithoutAnotherModelCall() = runTest {
        val session = Session { AgentActionResult.failure(Code.PERMISSION_DENIED, "denied") }
        val result = AgentRunner { _, _ -> ModelReply("test", click) }.run(task, session)
        assertEquals(End.EXECUTION_ERROR, result.end)
        assertEquals(Code.PERMISSION_DENIED, result.steps.single().code)
        assertEquals(1, result.calls.size)
    }

    @Test
    fun authorityAndBudgetPreventDispatch() = runTest {
        val runner = AgentRunner { _, _ -> ModelReply("test", click) }
        val empty = Session(remainingSteps = 0)
        assertEquals(End.STEP_LIMIT, runner.run(task, empty).end)
        assertTrue(empty.actions.isEmpty())
        val denied = Session().apply { denied = true }
        assertEquals(End.DISPATCH_DENIED, runner.run(task, denied).end)
        assertTrue(denied.actions.isEmpty())
        val never = AgentRunner { _, _ -> error("Must not send an unauthorized screen") }
        assertEquals(End.OUT_OF_SCOPE, never.run(task, Session(pkg = "other.app")).end)
        assertEquals(End.OBSERVATION_ERROR, never.run(task, Session(emptyList())).end)
    }

    @Test
    fun transportRetryIsBoundedAndAuthenticationFailureIsTerminal() = runTest {
        val unavailable = AgentRunner { _, _ ->
            ModelReply("test", error = "HTTP 503", retryable = true)
        }
        assertEquals(2, unavailable.run(task, Session()).calls.size)
        val auth = AgentRunner { _, _ ->
            ModelReply("test", error = "HTTP 401")
        }
            .run(task, Session())
        assertEquals(End.MODEL_ERROR, auth.end)
        assertEquals(1, auth.calls.size)
    }

    @Test
    fun foregroundChangesWhileThinkingAreDecidedAtDispatchEvenForBack() = runTest {
        val original = Session()
        var foreground = "test.app"
        var presented: HarnessObservation? = null
        val runtime =
            object : HarnessSession by original {
                override suspend fun dispatch(
                    screen: HarnessObservation,
                    action: AgentAction,
                ): Dispatch {
                    presented = screen
                    if (foreground != screen.packageName)
                        return Dispatch.Denied("foreground changed")
                    return original.dispatch(screen, action)
                }
            }
        val runner = AgentRunner { _, _ ->
            foreground = "another.app"
            ModelReply("test", """{"action":"back"}""")
        }
        val result = runner.run(task, runtime)
        assertEquals(End.DISPATCH_DENIED, result.end)
        assertEquals("obs-1", presented?.id)
        assertTrue(original.actions.isEmpty())
        assertEquals(task.maxSteps, runtime.remainingSteps)
    }

    @Test
    fun reusedNodeNumberAfterStaleTargetNeedsNewDecisionAndObservationId() = runTest {
        val session =
            Session(listOf("[1] old", "[1] new", "Android 16"), 2) { action ->
                if (action.observationId == "obs-1")
                    AgentActionResult.failure(Code.STALE_NODE, "expired")
                else AgentActionResult.success()
            }
        val result = AgentRunner { _, user ->
            when {
                "[1] old" in user -> ModelReply("test", click)
                "[1] new" in user -> {
                    assertTrue(user.contains("STALE_NODE"))
                    assertTrue(user.contains("remaining: 1"))
                    ModelReply("test", click)
                }
                else -> ModelReply("test", finish)
            }
        }
            .run(task, session)
        assertEquals(End.MODEL_FINISHED, result.end)
        assertEquals(3, result.calls.size)
        assertEquals(listOf("obs-1", "obs-2"), session.actions.map { it.observationId })
        assertEquals(listOf(Code.STALE_NODE, Code.SUCCESS), result.steps.map { it.code })
        assertEquals(0, session.remainingSteps)
    }

    @Test
    fun cancellationWinsOverLateObservationFailureAndDispatchDenial() = runTest {
        for (stopDuringRead in listOf(true, false)) {
            val delegate = Session()
            val session =
                object : HarnessSession by delegate {
                    override suspend fun observe(): Observation {
                        if (!stopDuringRead) return delegate.observe()
                        currentCoroutineContext().cancel()
                        return Observation.Failed("session closed")
                    }

                    override suspend fun dispatch(
                        screen: HarnessObservation,
                        action: AgentAction,
                    ): Dispatch {
                        currentCoroutineContext().cancel()
                        return Dispatch.Denied("session closed")
                    }
                }
            var published: AgentRunResult? = null
            val job = launch {
                published = AgentRunner { _, _ -> ModelReply("test", click) }.run(task, session)
            }
            job.join()
            assertTrue(job.isCancelled)
            assertNull("Stopped session published a business failure", published)
        }
    }

    @Test
    fun cancelDuringInferenceOrAsResponseReturnsPreventsDispatch() = runTest {
        val session = Session()
        val entered = CompletableDeferred<Unit>()
        val waiting = launch {
            AgentRunner { _, _ ->
                    entered.complete(Unit)
                    awaitCancellation()
                }
                .run(task, session)
        }
        entered.await()
        waiting.cancelAndJoin()
        val late = launch {
            AgentRunner { _, _ ->
                    currentCoroutineContext().cancel()
                    ModelReply("test", click)
                }
                .run(task, session)
        }
        late.join()
        assertTrue(late.isCancelled)
        assertTrue(session.actions.isEmpty())
    }
}
