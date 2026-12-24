package li.gkd.app.ui.home

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarDefaults
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Color
import li.gkd.app.ui.component.GkIconButton
import li.gkd.app.ui.component.GkIcons
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import li.gkd.app.ui.component.GkIcon
import li.gkd.app.ui.component.GkScaffold

// A desktop device profile supplies Android's bottom inset; Android uses native defaults.
val LocalHomeNavigationInsets = staticCompositionLocalOf<WindowInsets?> { null }

@Composable
fun GkHomeScaffold(
    page: ScaffoldExt,
    selectedTab: BottomNavItem,
    onSelectTab: (BottomNavItem) -> Unit,
) {
    GkScaffold(
        modifier = page.modifier,
        topBar = page.topBar,
        floatingActionButton = page.floatingActionButton,
        bottomBar = {
            if (selectedTab in BottomNavItem.primary) NavigationBar(
                containerColor = MaterialTheme.colorScheme.surface,
                windowInsets =
                    LocalHomeNavigationInsets.current ?: NavigationBarDefaults.windowInsets,
            ) {
                BottomNavItem.primary.forEach { item ->
                    NavigationBarItem(
                        selected = item == selectedTab,
                        onClick = { onSelectTab(item) },
                        icon = { GkIcon(item.icon, Modifier.size(23.dp), contentDescription = item.label) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = Color(0xFF514FFF),
                            indicatorColor = Color(0xFFEEF2FF),
                        ),
                    )
                }
            }
        },
        content = page.content,
    )
}

@Composable
fun GkHomeBack(state: HomeState) {
    GkIconButton(GkIcons.ArrowBack, onClick = state::goBack)
}
