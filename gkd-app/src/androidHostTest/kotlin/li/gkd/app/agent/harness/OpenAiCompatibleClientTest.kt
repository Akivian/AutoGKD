package li.gkd.app.agent.harness

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondText
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import li.gkd.app.agent.AgentAction
import li.gkd.app.agent.AgentActionExecutor
import li.gkd.app.agent.AgentActionResult
import org.junit.Assert.*
import org.junit.Test

class OpenAiCompatibleClientTest {
    private val consent = MutableStateFlow(true)

    @Test
    fun revocationCancelsInflightRequestAndBlocksResend() = runBlocking {
        val received = CompletableDeferred<Unit>()
        var calls = 0
        val server =
            embeddedServer(CIO, host = "127.0.0.1", port = 0) {
                routing {
                    post("/chat/completions") {
                        calls++
                        received.complete(Unit)
                        delay(1000)
                        call.respondText(completion("late"), ContentType.Application.Json)
                    }
                }
            }
        try {
            server.start()
            val port = server.engine.resolvedConnectors().single().port
            OpenAiCompatibleClient("http://127.0.0.1:$port", "fixture", "mock", consent).use {
                client ->
                val first = launch { client.request("system", "goal") }
                kotlinx.coroutines.withTimeout(5000) { received.await() }
                consent.value = false
                first.join()
                assertTrue(first.isCancelled)
                val retry = launch { client.request("system", "goal") }
                retry.join()
                assertTrue(retry.isCancelled)
                assertEquals(1, calls)
            }
        } finally {
            server.stop(0, 1000)
        }
    }

    @Test
    fun delayedFirstByteWithinRequestDeadline() = runBlocking {
        val server =
            embeddedServer(CIO, host = "127.0.0.1", port = 0) {
                routing {
                    post("/chat/completions") {
                        delay(11_000)
                        call.respondText(completion("ok"), ContentType.Application.Json)
                    }
                }
            }
        try {
            server.start()
            val url = "http://127.0.0.1:${server.engine.resolvedConnectors().single().port}"
            val result =
                OpenAiCompatibleClient(url, "fixture", "mock", consent, timeoutMillis = 20_000)
                    .use {
                        it.request("system", "goal")
                    }
            assertNull(result.error)
            assertEquals("ok", result.content)
        } finally {
            server.stop(0, 1000)
        }
    }

    @Test
    fun flashBudgetAndThinkingSettingsAreOptIn() = runBlocking {
        val requests = mutableListOf<String>()
        val server =
            embeddedServer(CIO, host = "127.0.0.1", port = 0) {
                routing {
                    post("/chat/completions") {
                        requests.add(call.receiveText())
                        call.respondText(completion("ok"), ContentType.Application.Json)
                    }
                }
            }
        try {
            server.start()
            val url = "http://127.0.0.1:${server.engine.resolvedConnectors().single().port}"
            for (flash in listOf(false, true)) {
                OpenAiCompatibleClient(url, "fixture", "mock", consent, flashFixture = flash).use {
                    assertNull(it.request("system", "task").error)
                }
            }
            val normal = Json.parseToJsonElement(requests.first()).jsonObject
            assertFalse("thinking" in normal || "max_tokens" in normal)
            val flash = Json.parseToJsonElement(requests.last()).jsonObject
            assertEquals("disabled", flash["thinking"]!!.jsonObject["type"]!!.jsonPrimitive.content)
            assertEquals("1024", flash["max_tokens"].toString())
        } finally {
            server.stop(0, 1000)
        }
    }

    private fun completion(content: String) = buildJsonObject {
        put("model", "served-model")
        putJsonArray("choices") {
            add(
                buildJsonObject {
                    putJsonObject("message") { put("content", content) }
                    put("finish_reason", "stop")
                },
            )
        }
        putJsonObject("usage") {
            put("prompt_tokens", 30)
            put("completion_tokens", 7)
            put("prompt_cache_hit_tokens", 12)
        }
    }
        .toString()

    @Test
    fun loopbackDrivesRealRunnerThroughBlankCorrectionThenClickAndFinish() = runBlocking {
        val requests = mutableListOf<Pair<String?, String>>()
        val server =
            embeddedServer(CIO, host = "127.0.0.1", port = 0) {
                routing {
                    post("/v1/chat/completions") {
                        requests.add(call.request.headers["Authorization"] to call.receiveText())
                        val content =
                            when (requests.size) {
                                1 -> "  "
                                2 -> """{"action":"click","nodeId":"2"}"""
                                else ->
                                    """{"action":"finish","answer":"16","evidence":"Android 16"}"""
                            }
                        call.respondText(completion(content), ContentType.Application.Json)
                    }
                }
            }
        try {
            server.start()
            val port = server.engine.resolvedConnectors().single().port
            val task =
                AgentTask("查看版本", setOf("test.app"), setOf(AgentAction.Type.CLICK), 1, 5000, 10)
            val actions = mutableListOf<AgentAction>()
            val executor = AgentActionExecutor {
                actions.add(it)
                AgentActionResult.success()
            }
            val session =
                object : HarnessSession {
                    override val remainingSteps
                        get() = task.maxSteps - actions.size

                    override suspend fun observe(): HarnessSession.Observation {
                        val tree = if (actions.isEmpty()) "[2] 关于手机" else "Android 16"
                        return HarnessSession.Observation.Ready(
                            HarnessObservation(
                                "screen",
                                "test.app",
                                tree,
                                setOf("2"),
                                0,
                                0,
                                100,
                                200,
                            ),
                        )
                    }

                    override suspend fun dispatch(screen: HarnessObservation, action: AgentAction) =
                        HarnessSession.Dispatch.Executed(executor.execute(action))
                }
            val result =
                OpenAiCompatibleClient(
                        "http://127.0.0.1:$port/v1/",
                        "fixture",
                        "requested",
                        consent,
                    )
                    .use {
                        withTimeout(10_000) { AgentRunner(it).run(task, session) }
                    }
            assertEquals(AgentRunResult.End.MODEL_FINISHED, result.end)
            assertEquals("2", actions.single().nodeId)
            assertEquals(3, requests.size)
            assertEquals("Bearer fixture", requests.first().first)
            val body = Json.parseToJsonElement(requests.first().second).jsonObject
            assertEquals("requested", body["model"]!!.jsonPrimitive.content)
            assertEquals(
                "json_object",
                body["response_format"]!!.jsonObject["type"]!!.jsonPrimitive.content,
            )
            val messages = body["messages"]!!.jsonArray
            assertEquals(
                listOf("system", "user"),
                messages.map { it.jsonObject["role"]!!.jsonPrimitive.content },
            )
            val rules = messages[0].jsonObject["content"]!!.jsonPrimitive.content
            assertTrue(rules.contains("\"action\":\"click\""))
            assertFalse(rules.contains("\"action\":\"input\""))
            assertTrue(requests.first().second.contains("关于手机"))
            assertTrue(requests[1].second.contains("Previous decision rejected"))
            assertFalse(requests.last().second.contains("关于手机"))
            assertEquals("served-model", result.calls.last().model)
            assertEquals(90L, result.calls.sumOf { it.promptTokens!! })
            assertEquals(21L, result.calls.sumOf { it.completionTokens!! })
            assertEquals(36L, result.calls.sumOf { it.cachedTokens!! })
        } finally {
            server.stop(0, 1000)
        }
    }

    @Test
    fun errorsNeverEchoProviderBodiesAndCancellationIsNotATimeout() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val server =
            embeddedServer(CIO, host = "127.0.0.1", port = 0) {
                routing {
                    post("/auth/chat/completions") {
                        call.respondText(
                            "sensitive provider error",
                            status = HttpStatusCode.Unauthorized,
                        )
                    }
                    post("/invalid/chat/completions") { call.respondText("{") }
                    post("/partial/chat/completions") {
                        val message = completion("""{"action":"back"}""")
                        call.respondText(message.replace("\"stop\"", "\"length\""))
                    }
                    post("/slow/chat/completions") {
                        entered.complete(Unit)
                        delay(5000)
                        call.respondText(completion("late"))
                    }
                }
            }
        try {
            server.start()
            val url = "http://127.0.0.1:${server.engine.resolvedConnectors().single().port}"
            fun client(path: String, timeout: Long = 10000) =
                OpenAiCompatibleClient("$url/$path", "fixture", "mock", consent, false, timeout)
            val auth = client("auth").use { it.request("system", "goal") }
            assertEquals("HTTP 401", auth.error)
            assertFalse(auth.retryable)
            val invalid = client("invalid").use { it.request("system", "goal") }
            assertEquals("Invalid completion envelope", invalid.error)
            val partial = client("partial").use { it.request("system", "goal") }
            assertEquals("Incomplete completion", partial.error)
            client("slow").use { slow ->
                val job = launch {
                    slow.request("system", "goal")
                    fail("Cancellation must not become a model reply")
                }
                withTimeout(3000) {
                    entered.await()
                    job.cancelAndJoin()
                }
            }
            val timeout = client("slow", 200).use { it.request("system", "goal") }
            assertEquals("Request timeout", timeout.error)
            assertTrue(timeout.retryable)
        } finally {
            server.stop(0, 1000)
        }
    }
}
