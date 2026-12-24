package li.gkd.app.ui.home

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import li.gkd.app.agent.AgentEnd
import li.gkd.app.agent.AgentRunState
import li.gkd.app.agent.AgentStart
import li.gkd.app.platform.PlatformResult
import li.gkd.app.resources.*
import li.gkd.app.ui.component.GkTopAppBar
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

@Composable
fun AgentHeading(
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

fun agentStartFeedback(result: PlatformResult<AgentStart>): StringResource? =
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

fun AgentEnd.labelResource(): StringResource = when (this) {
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
