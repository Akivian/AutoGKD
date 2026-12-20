package li.gkd.app.development

import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import li.gkd.app.agent.*
import li.gkd.app.agent.harness.*
import li.gkd.app.agent.harness.AndroidAgentSession.Companion.FIXTURE
import li.gkd.app.app.applicationScope
import li.gkd.app.matching.AndroidAutomationSessions
import li.gkd.app.settings.SettingsRepository

/** Exercise the actual prompt, parser, resolver and executor. Never replay a click. */
class FixtureDecisionModel : DecisionModel {
    private var requested = false

    override suspend fun request(system: String, user: String): ModelReply {
        val encoded = user.substringAfter("\nCurrent screen: ").substringBefore('\n')
        val lines = Json.decodeFromString<String>(encoded).lines()
        val target = Regex("""\[(\d+)] click "Click target"""", RegexOption.IGNORE_CASE)
        val id = lines.mapNotNull { target.matchEntire(it)?.groupValues?.get(1) }.singleOrNull()

        val decision =
            when {
                requested && "text \"Clicked 1\"" in lines ->
                    """{"action":"finish","answer":"Clicked once","evidence":"Clicked 1"}"""
                !requested && id != null && "text \"Agent fixture ready\"" in lines -> {
                    requested = true
                    """{"action":"click","nodeId":"$id"}"""
                }
                else -> """{"action":"fail","reason":"Unexpected fixture state"}"""
            }
        return ModelReply("fixture-local", decision)
    }
}

private class MatchEnabled : Exception()

private val fixtureRuns by lazy {
    AgentRunController(
        applicationScope(),
        { request ->
            when {
                request.packageName != FIXTURE -> AgentStart.Reason.OUT_OF_SCOPE
                SettingsRepository.settings.value.enableMatch -> AgentStart.Reason.MATCH_ENABLED
                AndroidAutomationSessions.service == null -> AgentStart.Reason.SERVICE_UNAVAILABLE
                else -> null
            }
        },
    ) { request, report ->
        val task =
            AgentTask(
                request.goal,
                setOf(FIXTURE),
                setOf(AgentAction.Type.CLICK, AgentAction.Type.WAIT),
                request.maxSteps,
                request.timeoutMillis,
                10,
            )
        try {
            withContext(Dispatchers.IO) {
                coroutineScope {
                    val monitor = launch {
                        SettingsRepository.settings.first { it.enableMatch }
                        throw MatchEnabled()
                    }
                    try {
                        AndroidAgentSession(task).use { session ->
                            AgentRunner(FixtureDecisionModel())
                                .run(task, session, report)
                                .toOutcome()
                        }
                    } finally {
                        monitor.cancel()
                    }
                }
            }
        } catch (_: MatchEnabled) {
            AgentOutcome(AgentEnd.MATCH_ENABLED)
        }
    }
}

/** One owner per DebugService. No model credentials, arbitrary goals or screen data over HTTP. */
class FixtureAgent : AutoCloseable {
    private var owned: String? = null
    private var closed = false

    @Synchronized
    private fun start(): AgentStart {
        if (closed) return AgentStart.Rejected(AgentStart.Reason.SERVICE_UNAVAILABLE)
        val result = fixtureRuns.start(AgentRequest("Click target once", FIXTURE, 1, 15000))
        if (result is AgentStart.Accepted) owned = result.runId
        return result
    }

    @Synchronized
    override fun close() {
        closed = true
        owned?.let { fixtureRuns.stop(it) }
    }

    fun register(route: Route) {
        route.post("/debug/android/agent/start") {
            when (val result = start()) {
                is AgentStart.Accepted -> call.respond(mapOf("runId" to result.runId))
                is AgentStart.Rejected -> call.respond(HttpStatusCode.Conflict, result.reason.name)
                AgentStart.Busy -> call.respond(HttpStatusCode.Conflict, "BUSY")
            }
        }
        route.post("/debug/android/agent/{id}/stop") {
            fixtureRuns.stop(requireNotNull(call.parameters["id"]))
            call.respond(mapOf("status" to "requested"))
        }
        route.get("/debug/android/agent/{id}") {
            val state = fixtureRuns.state.value
            val snapshot =
                when (state) {
                    is AgentRunState.Running -> state.snapshot
                    is AgentRunState.Stopping -> state.snapshot
                    is AgentRunState.Finished -> state.snapshot
                    AgentRunState.Idle -> null
                }
            if (snapshot == null || snapshot.runId != call.parameters["id"]) {
                call.respond(HttpStatusCode.NotFound)
                return@get
            }
            val stage =
                when (state) {
                    is AgentRunState.Finished -> state.end.name
                    is AgentRunState.Stopping -> "STOPPING"
                    else -> snapshot.progress.phase.name
                }
            call.respond(
                mapOf(
                    "runId" to snapshot.runId,
                    "stage" to stage,
                    "steps" to snapshot.progress.steps.toString(),
                    "calls" to snapshot.progress.modelCalls.toString(),
                ),
            )
        }
    }
}
