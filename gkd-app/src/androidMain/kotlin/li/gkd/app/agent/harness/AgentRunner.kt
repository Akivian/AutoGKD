package li.gkd.app.agent.harness

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import li.gkd.app.agent.AgentAction
import li.gkd.app.agent.AgentActionResult
import li.gkd.app.agent.AgentPhase
import li.gkd.app.agent.AgentProgress
import li.gkd.app.agent.harness.AgentRunResult.End

/** Runtime supplies a live budget and must authorize every dispatch, including non-node actions. */
interface HarnessSession {
    val remainingSteps: Int

    sealed interface Observation {
        class Ready(val screen: HarnessObservation) : Observation

        class Failed(val reason: String) : Observation
    }

    sealed interface Dispatch {
        class Executed(val result: AgentActionResult) : Dispatch

        class Denied(val reason: String) : Dispatch
    }

    suspend fun observe(): Observation

    /**
     * Check session, foreground, budget and required user confirmation at the point of dispatch.
     */
    suspend fun dispatch(screen: HarnessObservation, action: AgentAction): Dispatch
}

fun interface DecisionModel {
    /**
     * Remote implementations must authorize each send, including retries, and honor cancellation.
     */
    suspend fun request(system: String, user: String): ModelReply
}

class ModelReply(
    val model: String,
    val content: String = "",
    val promptTokens: Long? = null,
    val completionTokens: Long? = null,
    val cachedTokens: Long? = null,
    val error: String? = null,
    val retryable: Boolean = false,
)

/**
 * The caller owns the job and task deadline. No detached work or cancellation-to-error conversion.
 */
class AgentRunner(private val model: DecisionModel, private val initialProgress: RunProgress?) {
    constructor(model: DecisionModel) : this(model, null)

    suspend fun run(
        task: AgentTask,
        session: HarnessSession,
        report: (AgentProgress) -> Unit = {},
    ): AgentRunResult {
        val history = ExecutionHistory()
        val progress = initialProgress ?: RunProgress(report)
        while (true) {
            currentCoroutineContext().ensureActive()
            progress.emit(AgentPhase.OBSERVING)
            currentCoroutineContext().ensureActive()
            val reading = System.nanoTime()
            val observation = session.observe()
            progress.observed(
                observation is HarnessSession.Observation.Ready,
                System.nanoTime() - reading,
            )
            currentCoroutineContext().ensureActive()
            val screen =
                when (observation) {
                    is HarnessSession.Observation.Ready -> observation.screen
                    is HarnessSession.Observation.Failed ->
                        return history.finish(End.OBSERVATION_ERROR, observation.reason, null)
                }
            if (screen.packageName !in task.packages) {
                return history.finish(End.OUT_OF_SCOPE, screen.packageName, null)
            }
            val remaining = session.remainingSteps
            require(remaining in 0..task.maxSteps)
            if (remaining > 0 && history.stalled(screen)) {
                return history.finish(End.NO_PROGRESS, null, null)
            }
            val system = PromptBuilder.system(task, remaining)
            var correction: String? = null
            var retriedTransport = false
            var corrections = 0
            var attempt = 0
            var decision: AgentDecision
            while (true) {
                val user = PromptBuilder.user(task, screen, remaining, history, correction)
                progress.emit(AgentPhase.THINKING)
                currentCoroutineContext().ensureActive()
                val started = System.nanoTime()
                val reply = model.request(system, user)
                currentCoroutineContext().ensureActive()
                val elapsed = (System.nanoTime() - started) / 1_000_000
                progress.replied(reply, elapsed)
                history.record(
                    AgentRunResult.Call(
                        reply.model,
                        ++attempt,
                        elapsed,
                        reply.promptTokens,
                        reply.completionTokens,
                        reply.cachedTokens,
                        reply.error,
                    ),
                )
                if (reply.error != null) {
                    if (reply.retryable && !retriedTransport) {
                        retriedTransport = true
                        delay(500)
                        continue
                    }
                    return history.finish(End.MODEL_ERROR, reply.error, null)
                }
                try {
                    decision = DecisionParser.parse(reply.content, screen, task)
                    break
                } catch (e: IllegalArgumentException) {
                    progress.invalid()
                    if (corrections == 2) {
                        return history.finish(End.INVALID_DECISION, e.message, null)
                    }
                    corrections++
                    correction = e.message
                }
            }
            when (decision) {
                is AgentDecision.Finish ->
                    return history.finish(End.MODEL_FINISHED, decision.answer, decision.evidence)
                is AgentDecision.Fail ->
                    return history.finish(End.MODEL_FAILED, decision.reason, null)
                is AgentDecision.Act -> {
                    if (remaining == 0) return history.finish(End.STEP_LIMIT, null, null)
                    progress.emit(AgentPhase.EXECUTING, decision.action.type.name)
                    currentCoroutineContext().ensureActive()
                    val dispatch = session.dispatch(screen, decision.action)
                    progress.dispatched(decision.action.type.name, dispatch)
                    currentCoroutineContext().ensureActive()
                    val result =
                        when (dispatch) {
                            is HarnessSession.Dispatch.Denied ->
                                return history.finish(End.DISPATCH_DENIED, dispatch.reason, null)
                            is HarnessSession.Dispatch.Executed -> dispatch.result
                        }
                    history.record(screen, decision, result)
                    when (result.code) {
                        AgentActionResult.Code.SERVICE_UNAVAILABLE,
                        AgentActionResult.Code.FOREGROUND_CHANGED,
                        AgentActionResult.Code.PERMISSION_DENIED,
                        AgentActionResult.Code.INVALID_ARGUMENT,
                        AgentActionResult.Code.SCREEN_UNAVAILABLE ->
                            return history.finish(End.EXECUTION_ERROR, result.code.name, null)
                        else -> Unit
                    }
                }
            }
        }
    }
}
