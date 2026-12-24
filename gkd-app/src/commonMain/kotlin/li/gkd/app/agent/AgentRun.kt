package li.gkd.app.agent

import kotlinx.coroutines.flow.StateFlow

enum class AgentCapability {
    OBSERVE,
    INTERACT,
    FULL,
}

data class AgentRequest(
    val goal: String,
    val allowedPackages: Set<String>,
    val maxSteps: Int = 30,
    val timeoutMillis: Long = 300_000,
    val capability: AgentCapability = AgentCapability.INTERACT,
) {
    // Existing single-app callers (including the UI draft) cannot express a multi-app scope.
    constructor(
        goal: String,
        packageName: String,
        maxSteps: Int = 30,
        timeoutMillis: Long = 300_000,
    ) : this(goal, setOf(packageName), maxSteps, timeoutMillis)

    val packageName: String?
        get() = allowedPackages.singleOrNull()

    fun copy(packageName: String) = copy(allowedPackages = setOf(packageName))
}

sealed interface AgentStart {
    data class Accepted(val runId: String) : AgentStart

    data object Busy : AgentStart

    data class Rejected(val reason: Reason) : AgentStart

    enum class Reason {
        INVALID_REQUEST,
        OUT_OF_SCOPE,
        MATCH_ENABLED,
        SERVICE_UNAVAILABLE,
        MODEL_UNCONFIGURED,
        CONSENT_REQUIRED,
    }
}

enum class AgentPhase {
    PREPARING,
    OBSERVING,
    THINKING,
    EXECUTING,
}

enum class AgentEnd {
    MODEL_FINISHED,
    MODEL_FAILED,
    STEP_LIMIT,
    NO_PROGRESS,
    INVALID_DECISION,
    MODEL_ERROR,
    OBSERVATION_ERROR,
    EXECUTION_ERROR,
    OUT_OF_SCOPE,
    DISPATCH_DENIED,
    CANCELLED,
    TIMEOUT,
    MATCH_ENABLED,
}

data class AgentProgress(
    val phase: AgentPhase = AgentPhase.PREPARING,
    val steps: Int = 0,
    val modelCalls: Int = 0,
    val invalidDecisions: Int = 0,
    val failedActions: Int = 0,
    val observationMillis: Long = 0,
    val modelMillis: Long = 0,
    val elapsedMillis: Long = 0,
    val model: String? = null,
    val promptTokens: Long? = null,
    val completionTokens: Long? = null,
    val cachedTokens: Long? = null,
    val events: List<AgentEvent> = emptyList(),
)

/** Only sanitized operation names and result codes may enter the timeline. */
data class AgentEvent(
    val elapsedMillis: Long,
    val phase: AgentPhase,
    val operation: String?,
    val code: String?,
)

data class AgentSnapshot(val runId: String, val request: AgentRequest, val progress: AgentProgress)

sealed interface AgentRunState {
    data object Idle : AgentRunState

    data class Running(val snapshot: AgentSnapshot) : AgentRunState

    data class Stopping(val snapshot: AgentSnapshot) : AgentRunState

    data class Finished(val snapshot: AgentSnapshot, val end: AgentEnd, val answer: String?) :
        AgentRunState
}

interface AgentRuns {
    val state: StateFlow<AgentRunState>

    fun start(request: AgentRequest): AgentStart

    fun stop(runId: String)
}
