package li.gkd.app.ui.home

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
fun GkHomeHost(state: HomeState, page: @Composable (BottomNavItem) -> ScaffoldExt) {
    val selected by state.selectedTab.collectAsStateWithLifecycle()
    li.gkd.app.ui.platform.GkBackHandler(selected !in BottomNavItem.primary, onBack = state::goBack)
    val holder = rememberSaveableStateHolder()
    holder.SaveableStateProvider(selected.key) {
        val palette = MaterialTheme.colorScheme
        if (selected in BottomNavItem.primary && palette.surface.luminance() > 0.5f) {
            MaterialTheme(
                colorScheme = palette.copy(
                    background = Color.White,
                    surface = Color.White,
                    surfaceContainer = Color.White,
                    outlineVariant = Color(0xFFE1E4EA),
                    primary = Color(0xFF4845DE),
                )
            ) {
                GkHomeScaffold(page(selected), selected, state::clickTab)
            }
        } else {
            GkHomeScaffold(page(selected), selected, state::clickTab)
        }
    }
}

@Composable
fun ResetPageScrollOnRequest(
    state: HomeState,
    tab: BottomNavItem,
    reset: suspend () -> Unit,
) {
    val request by state.scrollResetRequest.collectAsStateWithLifecycle()
    val currentReset by rememberUpdatedState(reset)
    LaunchedEffect(request) {
        request
            ?.takeIf { it.navItem == tab }
            ?.let {
                currentReset()
                state.consumeScrollReset(it)
            }
    }
}
