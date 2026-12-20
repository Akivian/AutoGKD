package li.gkd.app.agent.harness

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.URLProtocol
import io.ktor.http.Url
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** One reusable client per provider configuration. Close with the owner of that configuration. */
class OpenAiCompatibleClient(
    baseUrl: String,
    private val apiKey: String,
    private val model: String,
    private val consent: StateFlow<Boolean>,
    private val jsonOutput: Boolean = true,
    private val timeoutMillis: Long = 60_000,
    private val flashFixture: Boolean = false,
) : DecisionModel, Closeable {
    private val endpoint = Url(baseUrl.trimEnd('/') + "/chat/completions")

    init {
        require(
            endpoint.protocol == URLProtocol.HTTPS ||
                (endpoint.protocol == URLProtocol.HTTP && endpoint.host == "127.0.0.1"),
        )
        require(
            endpoint.parameters.isEmpty() && endpoint.fragment.isEmpty() && endpoint.user == null,
        )
        require(timeoutMillis > 0 && apiKey.isNotBlank() && model.isNotBlank())
    }

    private val client =
        HttpClient(OkHttp) {
            followRedirects = false
            engine {
                config {
                    retryOnConnectionFailure(false)
                    followRedirects(false)
                    // Inference may take longer than OkHttp's 10 s idle read timeout.
                    // The cancellable deadline below covers headers and the entire body.
                    readTimeout(0, TimeUnit.MILLISECONDS)
                }
            }
        }

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun request(system: String, user: String): ModelReply = coroutineScope {
        val sending = currentCoroutineContext()
        val watcher = launch {
            consent.first { !it }
            sending[kotlinx.coroutines.Job]?.cancel(
                kotlinx.coroutines.CancellationException("Model consent revoked"),
            )
        }
        try {
            send(system, user)
        } finally {
            watcher.cancel()
        }
    }

    private suspend fun send(system: String, user: String): ModelReply {
        val body = buildJsonObject {
            put("model", model)
            if (flashFixture) {
                put("max_tokens", 1024)
                putJsonObject("thinking") { put("type", "disabled") }
            }
            if (jsonOutput) putJsonObject("response_format") { put("type", "json_object") }
            putJsonArray("messages") {
                addJsonObject {
                    put("role", "system")
                    put("content", system)
                }
                addJsonObject {
                    put("role", "user")
                    put("content", user)
                }
            }
        }
        return withTimeoutOrNull(timeoutMillis) {
            try {
                currentCoroutineContext().ensureActive()
                if (!consent.value)
                    throw kotlinx.coroutines.CancellationException("Model consent revoked")
                val response =
                    client.post(endpoint) {
                        bearerAuth(apiKey)
                        contentType(ContentType.Application.Json)
                        setBody(body.toString())
                    }
                if (!response.status.isSuccess()) {
                    val code = response.status.value
                    return@withTimeoutOrNull ModelReply(
                        model,
                        error = "HTTP $code",
                        retryable = code == 408 || code == 429 || code in 500..599,
                    )
                }
                val data = json.decodeFromString<Completion>(response.bodyAsText())
                val choice = data.choices.singleOrNull()
                val error =
                    when {
                        choice == null -> "Expected one completion"
                        choice.finishReason != null && choice.finishReason != "stop" ->
                            "Incomplete completion"
                        else -> null
                    }
                ModelReply(
                    data.model ?: model,
                    choice?.message?.content.orEmpty(),
                    data.usage?.prompt,
                    data.usage?.completion,
                    data.usage?.details?.cached ?: data.usage?.cacheHit,
                    error,
                )
            } catch (_: SerializationException) {
                ModelReply(model, error = "Invalid completion envelope")
            } catch (_: IOException) {
                currentCoroutineContext().ensureActive()
                ModelReply(model, error = "Network failure", retryable = true)
            }
        } ?: ModelReply(model, error = "Request timeout", retryable = true)
    }

    override fun close() = client.close()

    @Serializable
    private class Completion(
        val choices: List<Choice>,
        val model: String? = null,
        val usage: Usage? = null,
    )

    @Serializable
    private class Choice(
        val message: Message,
        @SerialName("finish_reason") val finishReason: String? = null,
    )

    @Serializable private class Message(val content: String? = null)

    @Serializable
    private class Usage(
        @SerialName("prompt_tokens") val prompt: Long? = null,
        @SerialName("completion_tokens") val completion: Long? = null,
        @SerialName("prompt_tokens_details") val details: Details? = null,
        @SerialName("prompt_cache_hit_tokens") val cacheHit: Long? = null,
    )

    @Serializable private class Details(@SerialName("cached_tokens") val cached: Long? = null)
}
