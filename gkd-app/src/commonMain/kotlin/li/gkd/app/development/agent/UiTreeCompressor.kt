package li.gkd.app.development.agent

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class AgentBounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    fun contains(x: Int, y: Int) = x >= left && x < right && y >= top && y < bottom
}

data class AgentUiNode(
    val role: String,
    val label: String,
    val resourceId: String,
    val state: List<String>,
    val actions: List<String>,
    val bounds: AgentBounds,
    val children: List<AgentUiNode>,
)

data class CompressedUiTree(
    val text: String,
    val targets: List<AgentUiNode>,
    val truncated: Boolean,
)

object UiTreeCompressor {
    fun compress(root: AgentUiNode, maxChars: Int = 8_000): CompressedUiTree {
        val text = StringBuilder()
        val targets = mutableListOf<AgentUiNode>()
        var truncated = false
        fun visit(node: AgentUiNode, depth: Int, parentLabel: String) {
            if (truncated) return
            val label = node.label.trim().replace(Regex("\\s+"), " ")
            val actionable = node.actions.isNotEmpty()
            val show =
                actionable ||
                    node.state.isNotEmpty() ||
                    (label.isNotEmpty() && label != parentLabel)
            if (show) {
                val line = buildString {
                    repeat(depth) { append("  ") }
                    if (actionable) append("[${targets.size + 1}] ")
                    append(node.role)
                    if (label.isNotEmpty()) append(" ").append(Json.encodeToString(label.take(180)))
                    if (node.resourceId.isNotEmpty())
                        append(" #").append(node.resourceId.takeLast(80))
                    if (node.state.isNotEmpty()) append(" ").append(node.state.joinToString(","))
                    if (actionable) {
                        append(" ").append(node.actions.joinToString("/"))
                        val (l, t, r, b) = node.bounds
                        append(" @").append(listOf(l, t, r, b).joinToString(","))
                    }
                    append('\n')
                }
                if (text.length + line.length > maxChars) {
                    truncated = true
                    return
                }
                text.append(line)
                if (actionable) targets.add(node)
            }
            node.children.forEach {
                visit(it, if (show) depth + 1 else depth, label.ifEmpty { parentLabel })
            }
        }
        visit(root, 0, "")
        return CompressedUiTree(text.toString(), targets, truncated)
    }
}
