package li.gkd.app.development.agent

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UiTreeCompressorTest {
    @Test
    fun keepsChildLabelUnderItsClickableParent() {
        val button =
            node("Button", actions = listOf("click"), children = listOf(node("Text", "Save")))
        val tree =
            UiTreeCompressor.compress(
                node("Layout", children = listOf(node("Row", children = listOf(button)))),
            )

        assertEquals("[1] Button click @0,0,40,40\n  Text \"Save\"\n", tree.text)
        assertEquals(listOf(button), tree.targets)
        assertFalse(tree.truncated)
    }

    @Test
    fun truncationDoesNotExposeAnIndexForAnOmittedTarget() {
        val first = node("Button", "A", listOf("click"))
        val second = node("Button", "B", listOf("click"))
        val tree =
            UiTreeCompressor.compress(
                node("Layout", children = listOf(first, second)),
                maxChars = 40,
            )

        assertEquals(listOf(first), tree.targets)
        assertTrue(tree.truncated)
        assertFalse("[2]" in tree.text)
    }

    private fun node(
        role: String,
        label: String = "",
        actions: List<String> = emptyList(),
        children: List<AgentUiNode> = emptyList(),
    ) = AgentUiNode(role, label, "", emptyList(), actions, AgentBounds(0, 0, 40, 40), children)
}
