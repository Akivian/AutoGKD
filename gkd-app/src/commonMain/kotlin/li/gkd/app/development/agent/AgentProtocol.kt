package li.gkd.app.development.agent

import kotlinx.serialization.Serializable

@Serializable
enum class AgentActionType {
    click,
    long_press,
    set_text,
    scroll_forward,
    scroll_backward,
    tap,
    swipe,
    launch,
    back,
    home,
    wait,
}

@Serializable
data class AgentAction(
    val type: AgentActionType,
    val observationId: String? = null,
    val node: Int? = null,
    val text: String? = null,
    val app: String? = null,
    val x: Int? = null,
    val y: Int? = null,
    val endX: Int? = null,
    val endY: Int? = null,
    val millis: Long? = null,
)

@Serializable
data class AgentObservation(
    val status: String,
    val observationId: String? = null,
    val packageName: String? = null,
    val windowId: Int? = null,
    val bounds: AgentBounds? = null,
    val tree: String = "",
    val truncated: Boolean = false,
)

@Serializable
data class AgentActionResult(
    val status: String,
    val observation: AgentObservation,
    val candidates: List<String> = emptyList(),
)
