package li.gkd.app.ui.home

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import li.gkd.app.agent.AgentRequest
import li.gkd.app.agent.AgentRunState
import li.gkd.app.agent.AgentRuns
import li.gkd.app.agent.AgentStart
import li.gkd.app.platform.PlatformResult

import li.gkd.app.agent.AgentCapability
import li.gkd.app.agent.AgentSettings

@kotlinx.serialization.Serializable
data class TaskDraft(
    val goal: String = "",
    val steps: String = "30",
    val seconds: String = "300",
    val packages: Set<String> = emptySet(),
    val level: AgentCapability = AgentCapability.INTERACT,
) {
    fun withinLimit(settings: AgentSettings?): TaskDraft =
        if (settings != null && level > settings.capability) copy(level = settings.capability) else this

    val validSteps get() = (steps.toIntOrNull() ?: 0) > 0
    val validSeconds get() = (seconds.toLongOrNull() ?: 0L) in 1L..(Long.MAX_VALUE / 1000L)

    val valid get() = goal.isNotBlank() && validSteps && validSeconds

    fun request(): AgentRequest? {
        if (!valid || packages.isEmpty() || packages.any { it.isBlank() }) return null
        return AgentRequest(goal.trim(), packages.toSet(), steps.toInt(), seconds.toLong() * 1000L, level)
    }
}

fun AgentRequest.editableDraft(): TaskDraft? {
    if (timeoutMillis % 1000L != 0L) return null
    val draft = TaskDraft(goal, maxSteps.toString(), (timeoutMillis / 1000).toString(), allowedPackages.toSet(), capability)
    return draft.takeIf { it.request() == this }
}

/** Owned by HomeViewModel. The host owns the controller and its lifetime. */
class TaskComposer(capability: PlatformResult<AgentRuns>,
    private val authorization: () -> AgentSettings?,) {
    val draft: StateFlow<TaskDraft>
        field = MutableStateFlow(TaskDraft().withinLimit(authorization()))

    val lastStart: StateFlow<PlatformResult<AgentStart>?>
        field = MutableStateFlow(null)

    val runs = (capability as? PlatformResult.Success)?.value

    fun edit(value: TaskDraft) {
        lastStart.value = null
        draft.value = value
    }

    fun permitted(value: TaskDraft, settings: AgentSettings?): Boolean {
        val request = value.request() ?: return false
        return settings != null && settings.consent && settings.permits(request)
    }

    fun submitDisplayed(displayed: TaskDraft) {
        if (displayed != draft.value || displayed.request() == null) return
        lastStart.value = submit()
    }

    fun submit(): PlatformResult<AgentStart> {
        val service = runs ?: return PlatformResult.Unsupported
        val request = draft.value.request()
            ?: return PlatformResult.Success(AgentStart.Rejected(AgentStart.Reason.INVALID_REQUEST))
        val saved = authorization()
        val reason = when {
            saved == null -> AgentStart.Reason.MODEL_UNCONFIGURED
            request.capability == AgentCapability.OBSERVE || !saved.permits(request) -> AgentStart.Reason.OUT_OF_SCOPE
            !saved.consent -> AgentStart.Reason.CONSENT_REQUIRED
            else -> null
        }
        if (reason != null) return PlatformResult.Success(AgentStart.Rejected(reason))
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
