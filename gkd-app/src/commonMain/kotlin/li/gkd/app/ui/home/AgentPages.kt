package li.gkd.app.ui.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.LocalTime
import li.gkd.app.agent.*
import li.gkd.app.platform.PlatformResult
import li.gkd.app.resources.*
import li.gkd.app.settings.SettingsRepository
import li.gkd.app.ui.MainViewModel
import li.gkd.app.ui.component.*
import li.gkd.app.ui.navigation.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

private val ink = Color(0xFF514FFF)
private val cardShape = RoundedCornerShape(20.dp)

@Composable
private fun Heading(
    composer: TaskComposer,
    title: String,
    icon: ImageVector? = null,
    desc: StringResource? = null,
    action: () -> Unit = {},
) {
    val state = composer.runs?.state?.collectAsStateWithLifecycle()?.value ?: AgentRunState.Idle
    AgentHeading(title, state, composer::stop) {
        if (icon != null && desc != null) {
            GkIconButton(icon, action, contentDescription = stringResource(desc))
        }
    }
}

@Composable
internal fun AgentHeading(
    title: String,
    state: AgentRunState,
    onStop: (String) -> Unit,
    idleAction: @Composable () -> Unit,
) {
    GkTopAppBar(
        title = {
            Text(title, fontWeight = FontWeight.SemiBold, maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        },
        actions = {
            when (state) {
                is AgentRunState.Running -> {
                    val displayedId = state.snapshot.runId
                    key(displayedId) {
                        OutlinedButton(
                            onClick = { onStop(displayedId) },
                            modifier = Modifier.padding(end = 12.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        ) { Text(stringResource(Res.string.agent_stop)) }
                    }
                }
                is AgentRunState.Stopping -> Text(
                    stringResource(Res.string.agent_stopping),
                    modifier = Modifier.padding(end = 16.dp),
                    style = MaterialTheme.typography.labelLarge,
                )
                AgentRunState.Idle, is AgentRunState.Finished -> idleAction()
            }
        },
    )
}

@Composable
private fun TaskLimits(value: TaskDraft, update: (TaskDraft) -> Unit) {
    OutlinedTextField(value.steps, { update(value.copy(steps = it)) },
        isError = !value.validSteps, singleLine = true, label = { Text(stringResource(Res.string.agent_steps)) })
    OutlinedTextField(value.seconds, { update(value.copy(seconds = it)) },
        isError = !value.validSeconds, singleLine = true, label = { Text(stringResource(Res.string.agent_seconds)) })
    if (!value.validSteps || !value.validSeconds) {
        Text(stringResource(Res.string.run_limits), color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun Options(composer: TaskComposer, dismiss: () -> Unit) {
    var value by remember { mutableStateOf(composer.draft.value) }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(Res.string.agent_options)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(Res.string.agent_target))
                TaskLimits(value) { value = it }
                Text(stringResource(Res.string.agent_overlay_note), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(enabled = value.validSteps && value.validSeconds, onClick = {
                composer.edit(value)
                dismiss()
            }) { Text(stringResource(Res.string.agent_done)) }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(Res.string.agent_cancel)) } },
    )
}

internal fun feedback(result: PlatformResult<AgentStart>): StringResource? =
    when (result) {
        PlatformResult.Unsupported -> Res.string.agent_unsupported
        is PlatformResult.Success -> when (val outcome = result.value) {
            AgentStart.Busy -> Res.string.agent_busy
            is AgentStart.Accepted -> null
            is AgentStart.Rejected -> when (outcome.reason) {
                AgentStart.Reason.INVALID_REQUEST -> Res.string.agent_invalid_request
                AgentStart.Reason.OUT_OF_SCOPE -> Res.string.agent_out_of_scope
                AgentStart.Reason.MATCH_ENABLED -> Res.string.agent_match_enabled
                AgentStart.Reason.SERVICE_UNAVAILABLE -> Res.string.agent_service_unavailable
                AgentStart.Reason.MODEL_UNCONFIGURED -> Res.string.agent_model_unconfigured
                AgentStart.Reason.CONSENT_REQUIRED -> Res.string.agent_consent_required
            }
        }
    }

internal fun AgentEnd.labelResource(): StringResource = when (this) {
    AgentEnd.MODEL_FINISHED -> Res.string.run_model_finished
    AgentEnd.MODEL_FAILED -> Res.string.run_model_failed
    AgentEnd.STEP_LIMIT -> Res.string.run_step_limit
    AgentEnd.NO_PROGRESS -> Res.string.run_no_progress
    AgentEnd.INVALID_DECISION -> Res.string.run_invalid_decision
    AgentEnd.MODEL_ERROR -> Res.string.run_model_error
    AgentEnd.OBSERVATION_ERROR -> Res.string.run_observation_error
    AgentEnd.EXECUTION_ERROR -> Res.string.run_execution_error
    AgentEnd.OUT_OF_SCOPE -> Res.string.run_out_of_scope
    AgentEnd.DISPATCH_DENIED -> Res.string.run_dispatch_denied
    AgentEnd.CANCELLED -> Res.string.run_cancelled
    AgentEnd.TIMEOUT -> Res.string.run_timeout
    AgentEnd.MATCH_ENABLED -> Res.string.run_match_enabled
}

@Composable
private fun ModelSettings(dismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(Res.string.agent_config)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                listOf(Res.string.run_provider, Res.string.run_model, Res.string.run_url,
                    Res.string.run_key, Res.string.run_consent).forEach {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(it), Modifier.weight(1f))
                        Text(stringResource(Res.string.run_missing), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Row {
                    TextButton(enabled = false, onClick = {}) { Text(stringResource(Res.string.run_test)) }
                    TextButton(enabled = false, onClick = {}) { Text(stringResource(Res.string.run_save)) }
                }
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text(stringResource(Res.string.agent_done)) } },
    )
}

@Composable
private fun Stats(snapshot: AgentSnapshot) {
    val progress = snapshot.progress
    Text(stringResource(Res.string.run_status, progress.steps.toString(),
        progress.elapsedMillis.toString(), progress.modelCalls.toString()),
        style = MaterialTheme.typography.bodyMedium)
    var details by remember(snapshot.runId) { mutableStateOf(false) }
    TextButton(onClick = { details = !details }) { Text(stringResource(Res.string.run_details)) }
    if (details) {
        progress.model?.let { Text(it) }
        Text(stringResource(Res.string.run_breakdown, progress.observationMillis.toString(),
            progress.modelMillis.toString(), progress.failedActions.toString(),
            progress.invalidDecisions.toString()))
        Text(stringResource(Res.string.run_usage, progress.promptTokens?.toString() ?: "—",
            progress.completionTokens?.toString() ?: "—", progress.cachedTokens?.toString() ?: "—"))
        progress.events.takeLast(100).forEach { event ->
            Text(listOfNotNull("+${event.elapsedMillis} ms", event.operation, event.code).joinToString(" · "))
        }
    }
}

@Composable
private fun Progress(composer: TaskComposer, state: AgentRunState, onRetry: () -> Unit = {}) {
    when (state) {
        AgentRunState.Idle -> Unit
        is AgentRunState.Running -> {
            val snapshot = state.snapshot
            Text(snapshot.request.goal, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            val phase = when (snapshot.progress.phase) {
                AgentPhase.PREPARING -> Res.string.agent_preparing
                AgentPhase.OBSERVING -> Res.string.agent_observing
                AgentPhase.THINKING -> Res.string.agent_thinking
                AgentPhase.EXECUTING -> Res.string.agent_executing
            }
            Text(stringResource(phase))
            Stats(snapshot)
        }
        is AgentRunState.Stopping -> {
            Text(state.snapshot.request.goal, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            Text(stringResource(Res.string.agent_stopping))
            Stats(state.snapshot)
        }
        is AgentRunState.Finished -> {
            Text(state.snapshot.request.goal)
            Text(stringResource(state.end.labelResource()), fontWeight = FontWeight.SemiBold)
            Stats(state.snapshot)
            state.answer?.let { Text(it) }
            if (state.snapshot.request.editableDraft() != null) {
                OutlinedButton(onClick = {
                    if (composer.restoreFinished(state.snapshot.runId)) onRetry()
                }) { Text(stringResource(Res.string.run_again)) }
            }
        }
    }
}

@Composable
fun assistantPage(vm: HomeViewModel): ScaffoldExt {
    var options by remember { mutableStateOf(false) }
    val composer = vm.composer
    var config by remember { mutableStateOf(false) }
    if (config) ModelSettings { config = false }
    if (options) Options(composer) { options = false }
    return ScaffoldExt(
        navItem = BottomNavItem.Assistant,
        topBar = { Heading(composer, stringResource(Res.string.agent_brand), GkIcons.Tune, Res.string.agent_options) { options = true } },
    ) { padding ->
        val draft by composer.draft.collectAsStateWithLifecycle()
        val state = composer.runs?.state?.collectAsStateWithLifecycle()?.value ?: AgentRunState.Idle
        val sample = stringResource(Res.string.agent_sample)
        var error by remember { mutableStateOf<StringResource?>(null) }
        Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding().padding(horizontal = 20.dp)) {
            val scroll = rememberScrollState()
            LaunchedEffect(state is AgentRunState.Running) { scroll.scrollTo(0) }
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
            ) {
                if (state == AgentRunState.Idle) {
                    GkIcon(GkIcons.Sparkle, Modifier.size(44.dp), tint = ink, contentDescription = null)
                    val greeting = when (LocalTime.now().hour) {
                        in 5..11 -> Res.string.agent_morning
                        in 12..17 -> Res.string.agent_day
                        else -> Res.string.agent_night
                    }
                    Text(stringResource(greeting), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                    Text(stringResource(Res.string.agent_goal), style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (draft.goal.isBlank()) {
                        OutlinedButton(onClick = { composer.edit(draft.copy(goal = sample)); error = null }) {
                            Text(sample)
                            GkIcon(GkIcons.OpenInNew, Modifier.padding(start = 8.dp).size(16.dp), ink, null)
                        }
                    }
                } else Progress(composer, state) { error = null }
            }
            if (state !is AgentRunState.Running && state !is AgentRunState.Stopping) {
                if (composer.runs == null) {
                    Text(stringResource(Res.string.run_unavailable), style = MaterialTheme.typography.bodySmall)
                }
                if (composer.runs != null && draft.goal.isBlank() && error == null) {
                    Text(stringResource(Res.string.run_empty), style = MaterialTheme.typography.bodySmall)
                }
                error?.let {
                    Text(stringResource(it), color = MaterialTheme.colorScheme.error)
                    when (it) {
                        Res.string.agent_match_enabled, Res.string.agent_service_unavailable ->
                            TextButton(onClick = { vm.homeState.openFromPrimary(BottomNavItem.Dashboard) }) {
                                Text(stringResource(Res.string.agent_service))
                            }
                        Res.string.agent_model_unconfigured, Res.string.agent_consent_required ->
                            TextButton(onClick = { config = true }) { Text(stringResource(Res.string.agent_config)) }
                        else -> Unit
                    }
                }
                TextButton(onClick = { options = true }) { Text(stringResource(Res.string.agent_target)) }
                OutlinedTextField(
                    value = draft.goal,
                    onValueChange = { composer.edit(draft.copy(goal = it)); error = null },
                    placeholder = { Text(stringResource(Res.string.agent_input)) },
                    modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                    shape = RoundedCornerShape(28.dp),
                    maxLines = 4,
                    trailingIcon = {
                        FilledIconButton(
                            enabled = composer.runs != null && draft.request() != null,
                            colors = IconButtonDefaults.filledIconButtonColors(containerColor = ink),
                            onClick = { error = feedback(composer.submit()) },
                        ) { GkIcon(GkIcons.ArrowUpward, contentDescription = stringResource(Res.string.agent_send)) }
                    },
                )
            }
        }
    }
}

@Composable
private fun Tile(label: String, icon: ImageVector, color: Color, modifier: Modifier, compact: Boolean = false, hint: String? = null, onClick: () -> Unit) {
    Surface(
        onClick = onClick, modifier = modifier.fillMaxHeight(), shape = cardShape,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        if (compact) {
            Column(Modifier.heightIn(min = 86.dp).padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                GkIcon(icon, Modifier.size(20.dp), color, null)
                Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 2,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
        } else {
            Column(Modifier.heightIn(min = 116.dp).padding(18.dp), verticalArrangement = Arrangement.SpaceBetween) {
                Text(label, style = MaterialTheme.typography.titleMedium)
                hint?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                GkIcon(icon, Modifier.size(22.dp), color, null)
            }
        }
    }
}

@Composable
private fun ServiceSummary(vm: HomeViewModel, compact: Boolean) {
    val platform = dashboardPlatformState()
    val settings by SettingsRepository.settings.collectAsStateWithLifecycle()
    val count by SettingsRepository.actionCount.collectAsStateWithLifecycle()
    val open = { vm.homeState.openFromPrimary(BottomNavItem.Dashboard) }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = open).padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Surface(shape = CircleShape, modifier = Modifier.size(10.dp),
            color = if (platform.serviceEnabled) Color(0xFF529C43) else MaterialTheme.colorScheme.error) {}
        Column(Modifier.weight(1f)) {
            if (!compact) Text(stringResource(Res.string.agent_service), fontWeight = FontWeight.Bold)
            Text(stringResource(platform.subtitle(settings)), style = MaterialTheme.typography.bodyMedium)
            if (compact) Text(stringResource(Res.string.agent_count, count.toString()), style = MaterialTheme.typography.bodySmall)
        }
        GkIcon(GkIcons.KeyboardArrowRight, contentDescription = null)
    }
}

@Composable
fun toolsPage(vm: HomeViewModel): ScaffoldExt {
    val navigator = MainViewModel.requireCurrent().navigator
    val open = vm.homeState::openFromPrimary
    val subscriptions by vm.subscriptionsState.collectAsStateWithLifecycle()
    val errors = subscriptions.value?.refreshErrors?.size ?: 0
    var options by remember { mutableStateOf(false) }
    if (options) ModelSettings { options = false }
    return ScaffoldExt(
        navItem = BottomNavItem.Tools,
        topBar = { Heading(vm.composer, BottomNavItem.Tools.label, GkIcons.Settings, Res.string.settings_title) { open(BottomNavItem.Preferences) } },
    ) { padding ->
        Column(Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Surface(shape = cardShape, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                Box(Modifier.padding(horizontal = 16.dp)) { ServiceSummary(vm, false) }
            }
            Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Tile(stringResource(Res.string.agent_subscriptions), GkIcons.Folder, Color(0xFFE98208), Modifier.weight(1f),
                    hint = if (errors > 0) stringResource(Res.string.agent_refresh_failed, errors.toString()) else null) { open(BottomNavItem.SubsManage) }
                Tile(stringResource(Res.string.agent_apps), GkIcons.Cube, Color(0xFF009C9C), Modifier.weight(1f)) { open(BottomNavItem.AppList) }
            }
            Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Tile(stringResource(Res.string.agent_triggers), GkIcons.CalendarMonth, Color(0xFF2185CF), Modifier.weight(1f)) { navigator.navigate(ActionLogRoute()) }
                Tile(stringResource(Res.string.agent_settings), GkIcons.Settings, Color(0xFF8756CD), Modifier.weight(1f)) { open(BottomNavItem.Settings) }
            }
            Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Tile(stringResource(Res.string.agent_config), GkIcons.Sparkle, ink, Modifier.weight(1f)) { options = true }
                Tile(stringResource(Res.string.agent_advanced), GkIcons.Build, Color(0xFF159663), Modifier.weight(1f)) { navigator.navigate(AdvancedPageRoute) }
            }
        }
    }
}

@Composable
fun tasksPage(vm: HomeViewModel): ScaffoldExt = ScaffoldExt(
    navItem = BottomNavItem.Tasks,
    topBar = { Heading(vm.composer, BottomNavItem.Tasks.label) },
) { padding ->
    val sample = stringResource(Res.string.agent_sample)
    val state = vm.composer.runs?.state?.collectAsStateWithLifecycle()?.value ?: AgentRunState.Idle
    Column(Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        ServiceSummary(vm, true)
        if (state is AgentRunState.Running || state is AgentRunState.Stopping) Progress(vm.composer, state)
        val saved by vm.library.shortcuts.collectAsStateWithLifecycle()
        val failed by vm.library.failed.collectAsStateWithLifecycle()
        var editing by remember { mutableStateOf<TaskDraft?>(null) }
        var creating by remember { mutableStateOf(false) }
        Text(stringResource(Res.string.agent_shortcuts), style = MaterialTheme.typography.titleLarge)
        if (failed) Text(stringResource(Res.string.agent_storage_error), color = MaterialTheme.colorScheme.error)
        editing?.let { task ->
            AlertDialog(
                onDismissRequest = { editing = null },
                title = { Text(stringResource(if (creating) Res.string.agent_create else Res.string.agent_shortcuts)) },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        Text(stringResource(Res.string.agent_target))
                        if (creating) {
                            OutlinedTextField(
                                task.goal, { editing = task.copy(goal = it) },
                                label = { Text(stringResource(Res.string.agent_input)) },
                                maxLines = 4,
                            )
                            TaskLimits(task) { editing = it }
                        } else {
                            Text(task.goal)
                            Text(stringResource(Res.string.run_saved_limits, task.steps, task.seconds),
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                },
                confirmButton = {
                    TextButton(enabled = task.request() != null, onClick = {
                        if (creating) vm.pin(task.copy(goal = task.goal.trim()))
                        else {
                            vm.composer.edit(task)
                            vm.homeState.selectTab(BottomNavItem.Assistant)
                        }
                        editing = null
                    }) { Text(stringResource(if (creating) Res.string.agent_pin else Res.string.agent_reuse)) }
                },
                dismissButton = {
                    TextButton(onClick = {
                        if (!creating) vm.unpin(task)
                        editing = null
                    }) { Text(stringResource(if (creating) Res.string.agent_cancel else Res.string.agent_remove)) }
                },
            )
        }
        // Once users have their own shortcuts, keep the example in Assistant only.
        val createIndex = maxOf(1, saved.size)
        for (first in 0..createIndex step 2) {
            Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                for (index in first..first + 1) {
                    val slot = Modifier.weight(1f)
                    when {
                        index > createIndex -> Spacer(slot)
                        index == createIndex ->
                            Tile(stringResource(Res.string.agent_create), GkIcons.Add, ink, slot, compact = true) {
                                creating = true
                                editing = vm.composer.draft.value
                            }
                        saved.isEmpty() ->
                            Tile(sample, GkIcons.PlayArrow, Color(0xFF009C9C), slot, compact = true) {
                                vm.composer.edit(vm.composer.draft.value.copy(goal = sample))
                                vm.homeState.selectTab(BottomNavItem.Assistant)
                            }
                        else -> {
                            val task = saved[index]
                            Tile(task.goal, GkIcons.Bolt, ink, slot, compact = true) {
                                creating = false
                                editing = task
                            }
                        }
                    }
                }
            }
        }
        Text(stringResource(Res.string.agent_recent), style = MaterialTheme.typography.titleLarge)
        if (state is AgentRunState.Finished) {
            Progress(vm.composer, state) {
                vm.homeState.selectTab(BottomNavItem.Assistant)
            }
            val task = state.snapshot.request.editableDraft()
            if (task != null && task !in saved) {
                TextButton(onClick = {
                    creating = true
                    editing = task
                }) { Text(stringResource(Res.string.agent_pin)) }
            }
        }
        Text(stringResource(Res.string.run_history), style = MaterialTheme.typography.bodySmall)
        if (state == AgentRunState.Idle) {
            TextButton(onClick = { vm.homeState.selectTab(BottomNavItem.Assistant) }) {
                Text(stringResource(Res.string.run_open_assistant))
            }
        }
    }
}
