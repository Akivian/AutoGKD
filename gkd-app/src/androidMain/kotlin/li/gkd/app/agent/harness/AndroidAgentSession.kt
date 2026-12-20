package li.gkd.app.agent.harness

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import li.gkd.app.agent.AgentAction
import li.gkd.app.agent.AgentActionExecutor
import li.gkd.app.agent.AgentActionResult
import li.gkd.app.agent.AndroidAgentActionBackend
import li.gkd.app.agent.observation.AndroidObservation
import li.gkd.app.matching.query.MatchNodeReadUnavailable
import li.gkd.app.settings.SettingsRepository

/** Serial, fixture-only session. Every observation replaces the previous one. */
class AndroidAgentSession(private val task: AgentTask) : HarnessSession, AutoCloseable {
    private val observation = AndroidObservation()
    private val executor = AgentActionExecutor(AndroidAgentActionBackend(observation))
    private var current: HarnessObservation? = null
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
        if (
            frame.left < 0 ||
                frame.top < 0 ||
                frame.right <= frame.left ||
                frame.bottom <= frame.top
        ) {
            observation.invalidate(frame.observationId)
            return HarnessSession.Observation.Failed("INVALID_BOUNDS")
        }
        val screen =
            HarnessObservation(
                frame.observationId,
                frame.packageName,
                frame.modelText,
                frame.nodeIds,
                frame.left,
                frame.top,
                frame.right,
                frame.bottom,
            )
        current = screen
        return HarnessSession.Observation.Ready(screen)
    }

    override suspend fun dispatch(
        screen: HarnessObservation,
        action: AgentAction,
    ): HarnessSession.Dispatch {
        currentCoroutineContext().ensureActive()
        if (
            current !== screen ||
                remainingSteps <= 0 ||
                screen.packageName !in task.packages ||
                screen.packageName != FIXTURE ||
                action.type !in task.actions ||
                SettingsRepository.settings.value.enableMatch
        )
            return HarnessSession.Dispatch.Denied("SESSION_UNAVAILABLE")
        val allowed =
            when (action.type) {
                AgentAction.Type.CLICK ->
                    action.observationId == screen.id &&
                        action.nodeId in screen.nodeIds &&
                        screen.tree.lineSequence().any {
                            it.equals(
                                "[${action.nodeId}] click \"Click target\"",
                                ignoreCase = true,
                            )
                        }
                AgentAction.Type.WAIT -> true
                else -> false
            }
        if (!allowed) return HarnessSession.Dispatch.Denied("UNSUPPORTED_TARGET")
        remainingSteps--
        return try {
            val result = executor.execute(action)
            if (
                action.type == AgentAction.Type.CLICK &&
                    result.code == AgentActionResult.Code.SUCCESS
            ) {
                beforeClick = screen.tree
            }
            HarnessSession.Dispatch.Executed(result)
        } finally {
            invalidate()
        }
    }

    private fun invalidate() {
        current?.let { observation.invalidate(it.id) }
        current = null
    }

    override fun close() {
        invalidate()
        beforeClick = null
    }

    companion object {
        const val FIXTURE = "li.gkd.a11y.fixture"
    }
}
