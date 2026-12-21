package li.gkd.app.ui.home

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import li.gkd.app.agent.AgentRequest
import li.gkd.app.agent.AgentRunState
import li.gkd.app.agent.AgentRuns
import li.gkd.app.agent.AgentStart
import li.gkd.app.platform.PlatformResult

const val AGENT_FIXTURE = "li.gkd.a11y.fixture"

@kotlinx.serialization.Serializable
data class TaskDraft(
    val goal: String = "",
    val steps: String = "30",
    val seconds: String = "300",
) {
    val validSteps get() = (steps.toIntOrNull() ?: 0) > 0
    val validSeconds get() = (seconds.toLongOrNull() ?: 0L) in 1L..(Long.MAX_VALUE / 1000L)

    fun request(): AgentRequest? {
        if (goal.isBlank() || !validSteps || !validSeconds) return null
        return AgentRequest(goal.trim(), AGENT_FIXTURE, steps.toInt(), seconds.toLong() * 1000L)
    }
}

internal fun AgentRequest.editableDraft(): TaskDraft? {
    if (packageName != AGENT_FIXTURE || timeoutMillis % 1000L != 0L) return null
    val draft = TaskDraft(goal, maxSteps.toString(), (timeoutMillis / 1000).toString())
    return draft.takeIf { it.request() == this }
}

/** Owned by HomeViewModel. The host owns the controller and its lifetime. */
class TaskComposer(private val capability: PlatformResult<AgentRuns>) {
    val draft: StateFlow<TaskDraft>
        field = MutableStateFlow(TaskDraft())

    val runs = (capability as? PlatformResult.Success)?.value

    fun edit(value: TaskDraft) {
        draft.value = value
    }

    fun submit(): PlatformResult<AgentStart> {
        val service = runs ?: return PlatformResult.Unsupported
        val request = draft.value.request()
            ?: return PlatformResult.Success(AgentStart.Rejected(AgentStart.Reason.INVALID_REQUEST))
        val outcome = service.start(request)
        if (outcome is AgentStart.Accepted) draft.value = draft.value.copy(goal = "")
        return PlatformResult.Success(outcome)
    }

    fun restoreFinished(displayedId: String): Boolean {
        val result = runs?.state?.value as? AgentRunState.Finished ?: return false
        if (result.snapshot.runId != displayedId) return false
        edit(result.snapshot.request.editableDraft() ?: return false)
        return true
    }

    fun stop(displayedId: String) {
        val service = runs ?: return
        val running = service.state.value as? AgentRunState.Running ?: return
        if (running.snapshot.runId == displayedId) service.stop(displayedId)
    }
}
