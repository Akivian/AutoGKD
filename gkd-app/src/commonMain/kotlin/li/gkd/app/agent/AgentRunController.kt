package li.gkd.app.agent

import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

data class AgentOutcome(val end: AgentEnd, val answer: String? = null)

/** One instance per application. Admission checks read cached state only. */
class AgentRunController(
    private val scope: CoroutineScope,
    private val reject: (AgentRequest) -> AgentStart.Reason?,
    private val execute: suspend (AgentRequest, (AgentProgress) -> Unit) -> AgentOutcome,
) : AgentRuns {
    override val state: StateFlow<AgentRunState>
        field = MutableStateFlow<AgentRunState>(AgentRunState.Idle)

    private val lock = Any()
    private var active: Job? = null

    override fun start(request: AgentRequest): AgentStart {
        val frozen =
            request.copy(
                allowedPackages =
                    java.util.Collections.unmodifiableSet(LinkedHashSet(request.allowedPackages)),
            )
        val id = UUID.randomUUID().toString()
        val job =
            synchronized(lock) {
                if (active != null) return AgentStart.Busy
                scope.ensureActive()
                if (
                    request.goal.isBlank() ||
                        frozen.allowedPackages.isEmpty() ||
                        frozen.allowedPackages.any { it.isBlank() } ||
                        request.maxSteps < 1 ||
                        request.timeoutMillis < 1
                )
                    return AgentStart.Rejected(AgentStart.Reason.INVALID_REQUEST)
                reject(frozen)?.let {
                    return AgentStart.Rejected(it)
                }

                val start = System.nanoTime()
                fun elapsed() = (System.nanoTime() - start) / 1_000_000
                var snapshot = AgentSnapshot(id, frozen, AgentProgress())
                var result = AgentOutcome(AgentEnd.EXECUTION_ERROR)
                fun publish(progress: AgentProgress) {
                    synchronized(lock) {
                        val current = state.value
                        val owner =
                            when (current) {
                                is AgentRunState.Running -> current.snapshot
                                is AgentRunState.Stopping -> current.snapshot
                                else -> return
                            }
                        if (owner.runId != id) return
                        snapshot = owner.copy(progress = progress.copy(elapsedMillis = elapsed()))
                        state.value =
                            if (current is AgentRunState.Stopping) {
                                AgentRunState.Stopping(snapshot)
                            } else {
                                AgentRunState.Running(snapshot)
                            }
                    }
                }

                val task =
                    scope.launch(start = CoroutineStart.LAZY) {
                        result =
                            try {
                                withTimeoutOrNull(request.timeoutMillis) {
                                    execute(frozen, ::publish)
                                } ?: AgentOutcome(AgentEnd.TIMEOUT)
                            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                throw cancelled
                            } catch (failure: Exception) {
                                // The application owns this job. Keep task failures local and omit
                                // sensitive details.
                                AgentOutcome(AgentEnd.EXECUTION_ERROR)
                            }
                    }
                active = task
                state.value = AgentRunState.Running(snapshot)
                // Also handles cancellation before the first instruction runs.
                task.invokeOnCompletion { cause ->
                    synchronized(lock) {
                        val outcome =
                            if (
                                cause is kotlinx.coroutines.CancellationException ||
                                    state.value is AgentRunState.Stopping
                            )
                                AgentOutcome(AgentEnd.CANCELLED)
                            else result
                        active = null
                        val last =
                            snapshot.copy(
                                progress = snapshot.progress.copy(elapsedMillis = elapsed()),
                            )
                        state.value = AgentRunState.Finished(last, outcome.end, outcome.answer)
                    }
                }
                task
            }
        job.start()
        return AgentStart.Accepted(id)
    }

    override fun stop(runId: String) {
        val job =
            synchronized(lock) {
                val running = state.value as? AgentRunState.Running ?: return
                if (running.snapshot.runId != runId) return
                state.value = AgentRunState.Stopping(running.snapshot)
                active
            }
        job?.cancel()
    }
}
