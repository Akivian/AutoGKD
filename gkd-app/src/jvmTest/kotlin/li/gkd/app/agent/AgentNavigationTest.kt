package li.gkd.app.agent

import kotlin.test.*
import li.gkd.app.ui.home.BottomNavItem
import li.gkd.app.ui.home.HomeState

class AgentNavigationTest {
    @Test
    fun legacyKeysRemainStableAndDetailsReturnToSource() {
        val state = HomeState()
        assertEquals(BottomNavItem.Assistant, state.selectedTab.value)
        assertEquals(listOf(4, 5, 6), BottomNavItem.primary.map { it.key })
        assertEquals(listOf(0, 1, 2, 3), BottomNavItem.allSubObjects.take(4).map { it.key })
        for (source in BottomNavItem.primary) {
            state.clickTab(source)
            for (target in BottomNavItem.allSubObjects.take(4)) {
                state.openFromPrimary(target)
                assertEquals(target, state.selectedTab.value)
                state.goBack()
                assertEquals(source, state.selectedTab.value)
            }
        }
    }
}
