package li.gkd.app.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import li.gkd.app.agent.AgentActionResult.Code

/** Allows offline tests to exercise the same execution contract as Android. */
fun interface AgentActionBackend {
    suspend fun dispatch(action: AgentAction): AgentActionResult
}

class AgentActionExecutor(private val backend: AgentActionBackend) {
    suspend fun execute(action: AgentAction?): AgentActionResult {
        val started = System.nanoTime()
        val result = try {
            currentCoroutineContext().ensureActive()
            val error = action?.validationError()
            when {
                action == null -> AgentActionResult.failure(Code.INVALID_ARGUMENT, "action is required")
                error != null -> AgentActionResult.failure(Code.INVALID_ARGUMENT, error)
                action.type == AgentAction.Type.WAIT -> {
                    delay(action.durationMillis)
                    AgentActionResult.success()
                }
                else -> backend.dispatch(action)
            }
        } catch (error: CancellationException) {
            // The runtime owns cancellation and must be able to stop the task immediately.
            throw error
        } catch (error: SecurityException) {
            AgentActionResult.failure(Code.PERMISSION_DENIED, "Android denied the action")
        } catch (error: Exception) {
            AgentActionResult.failure(Code.EXECUTION_ERROR, error.javaClass.simpleName)
        }
        return result.withElapsedMillis((System.nanoTime() - started) / 1_000_000)
    }
}
