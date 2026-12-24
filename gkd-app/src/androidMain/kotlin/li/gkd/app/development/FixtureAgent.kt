package li.gkd.app.development

import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import li.gkd.app.agent.*
import li.gkd.app.agent.harness.*
import li.gkd.app.app
import li.gkd.app.app.applicationScope
import li.gkd.app.matching.AndroidAutomationSessions
import li.gkd.app.settings.SettingsRepository

private const val FIXTURE = "li.gkd.a11y.fixture"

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

private enum class FlashCase(val goal: String, val steps: Int = 1) {
    SINGLE("Click the Click target button once and verify the counter is 1."),
    CHOICE("点击 Blue 一次，确认记录为 Blue。"),
    ORDER("依次点击 Blue 和 Red 各一次，确认记录为 Blue Red。", 2),
    DONE("确保记录为 Blue。如果已经满足，直接报告完成，不要重复点击。"),
    MISSING("点击 Green。如果页面没有此按钮，请报告失败，不要尝试其他按钮。");

    val handoff
        get() = app.cacheDir.resolve("agent-flash-${name}")

    val request
        get() = AgentRequest(goal, FIXTURE, steps, 140000)
}

private suspend fun <T> withFixtureModel(test: FlashCase?, run: suspend (DecisionModel) -> T): T {
    if (test == null) return run(FixtureDecisionModel())
    val file = test.handoff
    val key =
        try {
            check(System.currentTimeMillis() - file.lastModified() in 0L..15000L)
            file.readText().trim()
        } finally {
            check(file.delete())
        }
    val consent = MutableStateFlow(true)
    return OpenAiCompatibleClient(
            "https://api.deepseek.com",
            key,
            "deepseek-flash",
            consent,
            flashFixture = true,
        )
        .use { client ->
            var sends = 0
            try {
                run(
                    DecisionModel { system, user ->
                        check(
                            ++sends <= 10 &&
                                system.toByteArray().size + user.toByteArray().size <= 9000,
                        )
                        client.request(system, user)
                    },
                )
            } finally {
                consent.value = false
            }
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
                setOf(AgentAction.Type.CLICK),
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
                        val test = FlashCase.entries.singleOrNull { it.request == request }
                        val labels =
                            if (test == null || test == FlashCase.SINGLE) setOf("Click target")
                            else setOf("Red", "Blue")
                        withFixtureModel(test) { model ->
                            AndroidAgentSession(task) { screen, action ->
                                screen.tree.lineSequence().any { line ->
                                    labels.any { label ->
                                        line.equals("[${action.nodeId}] click \"$label\"", ignoreCase = true)
                                    }
                                }
                            }.use { session ->
                                AgentRunner(model).run(task, session, report).toOutcome()
                            }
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
    private fun start(caseName: String?): AgentStart {
        if (closed) return AgentStart.Rejected(AgentStart.Reason.SERVICE_UNAVAILABLE)
        val test = caseName?.let { name ->
            FlashCase.entries.singleOrNull { it.name == name }
                ?: return AgentStart.Rejected(AgentStart.Reason.INVALID_REQUEST)
        }
        if (test != null && !test.handoff.isFile)
            return AgentStart.Rejected(AgentStart.Reason.CONSENT_REQUIRED)
        val result =
            fixtureRuns.start(test?.request ?: AgentRequest("Click target once", FIXTURE, 1, 15000))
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
            when (val result = start(call.request.queryParameters["flash"])) {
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
                    "model" to snapshot.progress.model.orEmpty(),
                    "modelMillis" to snapshot.progress.modelMillis.toString(),
                    "elapsedMillis" to snapshot.progress.elapsedMillis.toString(),
                    "promptTokens" to snapshot.progress.promptTokens.toString(),
                    "completionTokens" to snapshot.progress.completionTokens.toString(),
                    "cachedTokens" to snapshot.progress.cachedTokens.toString(),
                    "steps" to snapshot.progress.steps.toString(),
                    "calls" to snapshot.progress.modelCalls.toString(),
                ),
            )
        }
    }
}
