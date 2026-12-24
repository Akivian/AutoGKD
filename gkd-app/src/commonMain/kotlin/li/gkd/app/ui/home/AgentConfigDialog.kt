package li.gkd.app.ui.home

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import li.gkd.app.agent.AgentCapability
import li.gkd.app.agent.AgentSettings
import li.gkd.app.platform.PlatformResult
import li.gkd.app.state.Loadable
import li.gkd.app.resources.*
import org.jetbrains.compose.resources.stringResource

private val AgentCapability.label get() = when (this) {
    AgentCapability.OBSERVE -> Res.string.host_observe
    AgentCapability.INTERACT -> Res.string.host_interact
    AgentCapability.FULL -> Res.string.host_full
}

@Composable
fun scopeText(task: TaskDraft): String =
    if (task.packages.isEmpty()) stringResource(Res.string.host_choose)
    else stringResource(task.level.label) + " · " + task.packages.sorted().joinToString()

@Composable
private fun ScopePicker(
    config: AgentConfiguration,
    selected: Set<String>,
    level: AgentCapability,
    limit: AgentSettings?,
    update: (Set<String>, AgentCapability) -> Unit,
) {
    var picking by remember { mutableStateOf(false) }
    Text(stringResource(Res.string.host_limit), style = MaterialTheme.typography.titleMedium)
    // OBSERVE stays in the contract until a host can open the target app before observing.
    AgentCapability.entries.filter { it != AgentCapability.OBSERVE && (limit == null || it <= limit.capability) }.forEach { option ->
        TextButton(onClick = { update(selected, option) }) {
            RadioButton(selected = option == level, onClick = null)
            Text(stringResource(option.label), Modifier.padding(start = 8.dp))
        }
    }
    Text(stringResource(when (level) {
        AgentCapability.OBSERVE -> Res.string.host_read
        AgentCapability.INTERACT -> Res.string.host_touch
        AgentCapability.FULL -> Res.string.host_write
    }), style = MaterialTheme.typography.bodySmall)
    TextButton(onClick = { picking = true }) { Text(stringResource(Res.string.host_choose)) }
    selected.sorted().forEach { id ->
        TextButton(onClick = { update(selected - id, level) }) {
            Text(stringResource(Res.string.host_remove, id))
        }
    }
    if (picking) {
        var query by remember { mutableStateOf("") }
        val candidates by config.candidates.collectAsStateWithLifecycle(initialValue = Loadable.Loading)
        val apps = (candidates.value as? PlatformResult.Success)?.value.orEmpty()
        val matches = apps.filter {
            it.id != config.ownPackage && (limit == null || it.id in limit.allowedPackages) &&
                (it.id.contains(query, true) || it.name.contains(query, true))
        }
        AlertDialog(
            onDismissRequest = { picking = false },
            title = { Text(stringResource(Res.string.host_choose)) },
            text = {
                Column {
                    OutlinedTextField(query, { query = it }, singleLine = true,
                        label = { Text(stringResource(Res.string.host_search)) })
                    Text(stringResource(Res.string.host_catalog), style = MaterialTheme.typography.bodySmall)
                    if (matches.isEmpty()) Text(stringResource(when {
                        candidates is Loadable.Failure -> Res.string.host_apps_error
                        candidates == Loadable.Loading -> Res.string.host_loading
                        candidates.value == PlatformResult.Unsupported -> Res.string.host_discovery_unsupported
                        else -> Res.string.host_empty
                    }))
                    LazyColumn(Modifier.weight(1f, fill = false)) {
                        items(matches, key = { it.id }) { app ->
                            TextButton(onClick = {
                                update(if (app.id in selected) selected - app.id else selected + app.id, level)
                            }) {
                                Checkbox(app.id in selected, onCheckedChange = null)
                                Column(Modifier.weight(1f).padding(start = 8.dp)) {
                                    Text(app.name)
                                    Text(app.id, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { picking = false }) { Text(stringResource(Res.string.agent_done)) } },
        )
    }
}

@Composable
fun TaskScope(config: AgentConfiguration, task: TaskDraft, edit: (TaskDraft) -> Unit) {
    val current by config.state.collectAsStateWithLifecycle()
    val limit = current.settings
    LaunchedEffect(limit?.capability) { if (task != task.withinLimit(limit)) edit(task.withinLimit(limit)) }
    if (limit == null) Text(stringResource(if (current.status == ConfigStatus.UNAVAILABLE) Res.string.run_unavailable else Res.string.host_setup))
    else {
        ScopePicker(config, task.packages, task.level, limit) { ids, level ->
            edit(task.copy(packages = ids, level = level))
        }
        if (!limit.allowedPackages.containsAll(task.packages) || task.level > limit.capability)
            Text(stringResource(Res.string.agent_out_of_scope), color = MaterialTheme.colorScheme.error)
    }
}

@Composable
fun ModelSettings(config: AgentConfiguration, dismiss: () -> Unit) {
    val current by config.state.collectAsStateWithLifecycle()
    val saved = current.settings
    val status = current.status
    var value by remember(saved) { mutableStateOf(saved ?: AgentSettings("", "", emptySet())) }
    var secret by remember { mutableStateOf("") }
    var replacing by remember { mutableStateOf(false) }
    val editable = !current.busy && (status != ConfigStatus.LOAD_ERROR || replacing)
    val available = editable && status != ConfigStatus.UNAVAILABLE
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(Res.string.agent_config)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val message = when (status) {
                    ConfigStatus.UNAVAILABLE -> Res.string.host_unavailable
                    ConfigStatus.LOADING -> Res.string.host_loading
                    ConfigStatus.LOAD_ERROR -> Res.string.host_load_error
                    ConfigStatus.SAVING -> Res.string.host_saving
                    ConfigStatus.SAVED -> Res.string.host_saved
                    ConfigStatus.SAVE_ERROR -> Res.string.host_save_error
                    ConfigStatus.TESTING -> Res.string.host_testing
                    ConfigStatus.CONNECTED -> Res.string.host_connected
                    ConfigStatus.TEST_ERROR -> Res.string.host_test_error
                    ConfigStatus.READY -> if (saved == null) Res.string.host_setup else null
                }
                if (message != null) Text(stringResource(message))
                if (status == ConfigStatus.LOAD_ERROR && !replacing) {
                    TextButton(onClick = config::reload) { Text(stringResource(Res.string.host_retry)) }
                    TextButton(onClick = {
                        value = AgentSettings("", "", emptySet())
                        secret = ""
                        replacing = true
                    }) { Text(stringResource(Res.string.host_reset)) }
                }
                if (replacing && status != ConfigStatus.SAVED) {
                    Text(stringResource(Res.string.host_replace_warning))
                }
                if (editable) {
                    OutlinedTextField(value.baseUrl, { value = value.copy(baseUrl = it.trim()) },
                        singleLine = true, label = { Text(stringResource(Res.string.run_url)) })
                    OutlinedTextField(value.model, { value = value.copy(model = it) },
                        singleLine = true, label = { Text(stringResource(Res.string.run_model)) })
                    OutlinedTextField(secret, { secret = it }, enabled = available, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        visualTransformation = PasswordVisualTransformation(),
                        label = { Text(stringResource(Res.string.host_key)) })
                    TextButton(onClick = { value = value.copy(jsonOutput = !value.jsonOutput) }) {
                        Checkbox(value.jsonOutput, null)
                        Text(stringResource(Res.string.host_json))
                    }
                    ScopePicker(config, value.allowedPackages, value.capability, null) { ids, level ->
                        value = value.copy(allowedPackages = ids, capability = level)
                    }
                    TextButton(onClick = { value = value.copy(consent = !value.consent) }) {
                        Checkbox(value.consent, null)
                        Text(stringResource(Res.string.host_consent))
                    }
                    Text(stringResource(Res.string.host_cost), style = MaterialTheme.typography.bodySmall)
                    TextButton(enabled = available && saved == value && value.consent && secret.isEmpty(), onClick = config::test) {
                        Text(stringResource(Res.string.run_test))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = available && secret.isNotBlank() && value.baseUrl.isNotBlank() &&
                value.model.isNotBlank() && value.capability != AgentCapability.OBSERVE, onClick = {
                config.save(value, secret)
                secret = ""
            }) { Text(stringResource(if (replacing && status != ConfigStatus.SAVED) Res.string.host_replace else Res.string.run_save)) }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(Res.string.agent_done)) } },
    )
}
