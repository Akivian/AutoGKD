package li.gkd.app.agent.harness

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import li.gkd.app.agent.AgentAction
import li.gkd.app.agent.AgentActionExecutor
import li.gkd.app.agent.AgentActionResult
import li.gkd.app.agent.AgentEnd
import li.gkd.app.agent.AgentOutcome
import li.gkd.app.agent.AgentPhase
import li.gkd.app.agent.AndroidAgentActionBackend
import li.gkd.app.agent.observation.AndroidObservation
import li.gkd.app.agent.observation.ObservationSession
import li.gkd.app.app
import li.gkd.app.matching.AndroidAutomationSessions
import li.gkd.app.matching.MatchingRuntime
import li.gkd.app.matching.query.MatchNodeReadUnavailable
import li.gkd.app.model.ScreenSize
import li.gkd.app.settings.SettingsRepository
import li.gkd.app.util.ScreenUtils

/** Only clip the Harness view. The resolver must compare the original, unclipped tree. */
fun ObservationSession.Result.toHarnessObservation(display: ScreenSize): HarnessObservation? {
    if (failure != null) return null
    val x0 = maxOf(0, left)
    val y0 = maxOf(0, top)
    val x1 = minOf(display.width, right)
    val y1 = minOf(display.height, bottom)
    if (x0 >= x1 || y0 >= y1) return null
    return HarnessObservation(observationId, packageName, modelText, nodeIds, x0, y0, x1, y1)
}

/** Serial session. Every observation replaces the previous one. */
class AndroidAgentSession(
    private val task: AgentTask,
    private val acceptClick: (HarnessObservation, AgentAction) -> Boolean = { _, _ -> true },
) : HarnessSession, AutoCloseable {
    private val observation = AndroidObservation()
    private var current: HarnessObservation? = null
    private var targets: Map<String, ObservationSession.TargetInfo> = emptyMap()
    private var beforeClick: String? = null
    override var remainingSteps = task.maxSteps
        private set

    override suspend fun observe(): HarnessSession.Observation {
        invalidate()
        val previous = beforeClick
        beforeClick = null
        val frame =
            try {
                var read = observation.observe(512, 64, 8000)
                // API 37 may acknowledge a click before the accessibility cache reflects its
                // result.
                for (backoff in listOf(50L, 100L, 200L, 400L)) {
                    if (previous == null || read.failure != null || read.modelText != previous)
                        break
                    observation.invalidate(read.observationId)
                    delay(backoff)
                    read = observation.observe(512, 64, 8000)
                }
                read
            } catch (error: MatchNodeReadUnavailable) {
                currentCoroutineContext().ensureActive()
                return HarnessSession.Observation.Failed(error.reason.wireValue)
            }
        frame.failure?.let {
            return HarnessSession.Observation.Failed(it.name)
        }
        val screen = frame.toHarnessObservation(ScreenUtils.getSize())
        if (screen == null) {
            observation.invalidate(frame.observationId)
            return HarnessSession.Observation.Failed("INVALID_BOUNDS")
        }
        current = screen
        targets = frame.targets
        return HarnessSession.Observation.Ready(screen)
    }

    /** The numbered target must report the requested action; Action rechecks the live node. */
    private fun offers(action: AgentAction, name: String): Boolean =
        action.observationId == current?.id &&
            action.nodeId in targets &&
            name in targets.getValue(action.nodeId).actions.split(',')

    private suspend fun foreground(): String? {
        val service = AndroidAutomationSessions.service ?: return null
        val reader = MatchingRuntime.nodeReader
        return reader
            .query {
                reader.read { AndroidAutomationSessions.getRoot(service)?.packageName?.toString() }
            }
            .takeIf { service === AndroidAutomationSessions.service }
    }

    suspend fun canSend(): Boolean {
        val source = current?.packageName ?: app.packageName
        return !SettingsRepository.settings.value.enableMatch &&
            (current == null || source in task.packages) &&
            foreground() == source
    }

    private suspend fun execute(source: String, action: AgentAction): HarnessSession.Dispatch {
        if (
            remainingSteps <= 0 ||
                action.type !in task.actions ||
                SettingsRepository.settings.value.enableMatch ||
                foreground() != source
        )
            return HarnessSession.Dispatch.Denied("SESSION_UNAVAILABLE")
        currentCoroutineContext().ensureActive()
        remainingSteps--
        val backend = AndroidAgentActionBackend(observation, expectedForeground = source)
        val result = AgentActionExecutor(backend).execute(action)
        if (
            action.type == AgentAction.Type.OPEN_APP &&
                result.code == AgentActionResult.Code.SUCCESS
        ) {
            for (attempt in 1..20) {
                delay(100)
                val active = foreground()
                if (active == action.appName) break
                if (active != null && active != source) break
            }
        }
        return HarnessSession.Dispatch.Executed(result)
    }

    // Bootstrap from the host without serializing its accessibility tree.
    suspend fun enter(model: DecisionModel, progress: RunProgress): AgentOutcome? {
        val active = foreground()
        if (active in task.packages) return null
        if (active != app.packageName || AgentAction.Type.OPEN_APP !in task.actions)
            return AgentOutcome(AgentEnd.OUT_OF_SCOPE)
        val first =
            task.packages.singleOrNull()
                ?: run {
                    progress.emit(AgentPhase.THINKING)
                    val start = System.nanoTime()
                    val reply =
                        model.request(
                            "Choose a starting package. Return only JSON {\"package\":\"exact allowed package\"}.",
                            Json.encodeToString(listOf(task.goal) + task.packages.sorted()),
                        )
                    progress.replied(reply, (System.nanoTime() - start) / 1_000_000)
                    if (reply.error != null) return AgentOutcome(AgentEnd.MODEL_ERROR)
                    val choice =
                        try {
                            Json.decodeFromString<Map<String, String>>(reply.content)["package"]
                        } catch (_: IllegalArgumentException) {
                            null
                        }
                    choice?.takeIf { it in task.packages }
                        ?: return AgentOutcome(AgentEnd.INVALID_DECISION)
                }
        progress.emit(AgentPhase.EXECUTING, "OPEN_APP")
        val result = execute(app.packageName, AgentAction.openApp(first))
        progress.dispatched("OPEN_APP", result)
        if (
            result !is HarnessSession.Dispatch.Executed ||
                result.result.code != AgentActionResult.Code.SUCCESS
        )
            return AgentOutcome(AgentEnd.DISPATCH_DENIED)
        return if (foreground() == first) null else AgentOutcome(AgentEnd.OUT_OF_SCOPE)
    }

    override suspend fun dispatch(
        screen: HarnessObservation,
        action: AgentAction,
    ): HarnessSession.Dispatch {
        currentCoroutineContext().ensureActive()
        if (current !== screen || screen.packageName !in task.packages)
            return HarnessSession.Dispatch.Denied("STALE_FRAME")
        return try {
            val allowed =
                when (action.type) {
                    AgentAction.Type.CLICK -> offers(action, "click") && acceptClick(screen, action)
                    AgentAction.Type.INPUT -> offers(action, "input")
                    AgentAction.Type.LONG_PRESS -> offers(action, "long_press")
                    AgentAction.Type.OPEN_APP -> action.appName in task.packages
                    AgentAction.Type.WAIT,
                    AgentAction.Type.SWIPE,
                    AgentAction.Type.BACK -> true
                    else -> false
                }
            if (!allowed) return HarnessSession.Dispatch.Denied("UNSUPPORTED_TARGET")
            val dispatch = execute(screen.packageName, action)
            if (
                dispatch is HarnessSession.Dispatch.Executed &&
                    dispatch.result.code == AgentActionResult.Code.SUCCESS &&
                    action.type == AgentAction.Type.CLICK
            )
                beforeClick = screen.tree
            dispatch
        } finally {
            invalidate()
        }
    }

    private fun invalidate() {
        current?.let { observation.invalidate(it.id) }
        current = null
        targets = emptyMap()
    }

    override fun close() {
        invalidate()
        beforeClick = null
    }
}
