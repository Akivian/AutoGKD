package li.gkd.app.agent.harness

import li.gkd.app.agent.AgentActionResult
import li.gkd.app.agent.AgentEnd
import li.gkd.app.agent.AgentEvent
import li.gkd.app.agent.AgentOutcome
import li.gkd.app.agent.AgentPhase
import li.gkd.app.agent.AgentProgress

/** Only model answers are displayable. Failure details may contain provider or screen data. */
fun AgentRunResult.toOutcome(): AgentOutcome {
    val reason =
        when (end) {
            AgentRunResult.End.MODEL_FINISHED -> AgentEnd.MODEL_FINISHED
            AgentRunResult.End.MODEL_FAILED -> AgentEnd.MODEL_FAILED
            AgentRunResult.End.STEP_LIMIT -> AgentEnd.STEP_LIMIT
            AgentRunResult.End.NO_PROGRESS -> AgentEnd.NO_PROGRESS
            AgentRunResult.End.INVALID_DECISION -> AgentEnd.INVALID_DECISION
            AgentRunResult.End.MODEL_ERROR -> AgentEnd.MODEL_ERROR
            AgentRunResult.End.OBSERVATION_ERROR -> AgentEnd.OBSERVATION_ERROR
            AgentRunResult.End.EXECUTION_ERROR -> AgentEnd.EXECUTION_ERROR
            AgentRunResult.End.OUT_OF_SCOPE -> AgentEnd.OUT_OF_SCOPE
            AgentRunResult.End.DISPATCH_DENIED -> AgentEnd.DISPATCH_DENIED
        }
    return AgentOutcome(reason, detail.takeIf { reason == AgentEnd.MODEL_FINISHED })
}

/** Owned by one serial loop. A missing usage field makes its aggregate unknown. */
class RunProgress(private val report: (AgentProgress) -> Unit) {
    private val started = System.nanoTime()
    private var current = AgentProgress()

    fun emit(phase: AgentPhase, operation: String? = null, code: String? = null) {
        val elapsed = (System.nanoTime() - started) / 1_000_000
        val event = AgentEvent(elapsed, phase, operation, code)
        current =
            current.copy(
                phase = phase,
                elapsedMillis = elapsed,
                events = (current.events + event).takeLast(100),
            )
        report(current)
    }

    fun observed(ready: Boolean, nanos: Long) {
        current = current.copy(observationMillis = current.observationMillis + nanos / 1_000_000)
        emit(AgentPhase.OBSERVING, code = if (ready) "READY" else "FAILED")
    }

    fun replied(reply: ModelReply, elapsed: Long) {
        fun total(previous: Long?, next: Long?): Long? =
            when {
                current.modelCalls == 0 -> next
                previous == null || next == null -> null
                else -> previous + next
            }
        current =
            current.copy(
                model = reply.model,
                modelCalls = current.modelCalls + 1,
                modelMillis = current.modelMillis + elapsed,
                promptTokens = total(current.promptTokens, reply.promptTokens),
                completionTokens = total(current.completionTokens, reply.completionTokens),
                cachedTokens = total(current.cachedTokens, reply.cachedTokens),
            )
        emit(AgentPhase.THINKING, code = if (reply.error == null) "RECEIVED" else "MODEL_ERROR")
    }

    fun invalid() {
        current = current.copy(invalidDecisions = current.invalidDecisions + 1)
        emit(AgentPhase.THINKING, code = "INVALID_DECISION")
    }

    fun dispatched(operation: String, dispatch: HarnessSession.Dispatch) {
        val code =
            when (dispatch) {
                is HarnessSession.Dispatch.Denied -> "DENIED"
                is HarnessSession.Dispatch.Executed -> {
                    val result = dispatch.result.code
                    current =
                        current.copy(
                            steps = current.steps + 1,
                            failedActions =
                                current.failedActions +
                                    if (result == AgentActionResult.Code.SUCCESS) 0 else 1,
                        )
                    result.name
                }
            }
        emit(AgentPhase.EXECUTING, operation, code)
    }
}
