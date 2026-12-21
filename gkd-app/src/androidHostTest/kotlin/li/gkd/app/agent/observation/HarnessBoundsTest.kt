package li.gkd.app.agent.observation

import li.gkd.app.agent.harness.toHarnessObservation
import li.gkd.app.model.ScreenSize
import org.junit.Assert.*
import org.junit.Test

class HarnessBoundsTest {
    private val display = ScreenSize(200, 100)
    private val session =
        ObservationSession(
            object : RawTree.Reader<RawTree.Node> {
                override fun snapshot(node: RawTree.Node) = node

                override fun child(node: RawTree.Node, index: Int): RawTree.Node = error("Leaf")
            },
        )

    private fun root(left: Int, top: Int, right: Int, bottom: Int) =
        RawTree.Node(
            "demo.app",
            1,
            0,
            "Button",
            null,
            "Click target",
            null,
            left,
            top,
            right,
            bottom,
            true,
            true,
            true,
            false,
            false,
            null,
        )

    @Test
    fun partiallyVisibleRootPreservesOriginalClickBinding() {
        val raw = root(-1, -10, 201, 110)
        val frame = session.observe(1, raw, 10, 2, 100)
        val screen = requireNotNull(frame.toHarnessObservation(display))
        assertEquals(
            listOf(0, 0, 200, 100),
            listOf(screen.left, screen.top, screen.right, screen.bottom),
        )
        assertEquals(-1, frame.left)
        assertEquals(frame.modelText, screen.tree)
        val id = screen.nodeIds.single()
        assertSame(raw, session.resolveCurrent(screen.id, id, raw, 1))
        assertNull(session.resolveCurrent(screen.id, id, raw, 1))
        val next = session.observe(1, raw, 10, 2, 100)
        assertNull(session.resolveCurrent(next.observationId, id, root(0, -10, 201, 110), 1))
    }

    @Test
    fun preservesInsetRootAndRejectsEmptyIntersections() {
        val screen =
            requireNotNull(
                session.observe(1, root(5, 6, 30, 40), 10, 2, 100).toHarnessObservation(display),
            )
        assertEquals(
            listOf(5, 6, 30, 40),
            listOf(screen.left, screen.top, screen.right, screen.bottom),
        )
        for (raw in
            listOf(
                root(-5, 0, 0, 5),
                root(200, 0, 220, 10),
                root(0, 100, 10, 105),
                root(0, -2, 20, 0),
                root(8, 0, 8, 9),
            )) {
            val frame = session.observe(1, raw, 10, 2, 100)
            assertNull(frame.failure)
            assertNull(frame.toHarnessObservation(display))
        }
    }
}
