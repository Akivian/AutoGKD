package li.gkd.app.development.agent

import android.app.NotificationManager
import android.os.SystemClock
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import li.gkd.app.app
import li.gkd.app.matching.AndroidAutomationSessions
import li.gkd.app.notif.ForegroundNotificationKey
import li.gkd.app.service.A11yService
import li.gkd.app.settings.SettingsRepository.settings

private const val leaseMillis = 8_000L
private const val runMillis = 120_000L
private const val maxSteps = 20

@Serializable private data class StartAgent(val packages: Set<String>)

@Serializable private data class AgentSessionId(val sessionId: String)

@Serializable private data class AgentStep(val sessionId: String, val action: AgentAction)

@Serializable private data class AgentStatus(val status: String)

private class AgentRequestException(val reason: String) : IllegalStateException(reason)

class AndroidAgentRoutes(private val scope: CoroutineScope) {
    private val lock = Any()
    private val observationSalt = UUID.randomUUID().toString()
    private var session: Session? = null
    private var operation: Job? = null
    private var expiry: Job? = null
    private var available = false
    val active: StateFlow<Boolean>
        field = MutableStateFlow(false)

    private class Session(val service: A11yService, val executor: AgentActionExecutor) {
        val id = UUID.randomUUID().toString()
        val deadline = SystemClock.elapsedRealtime() + runMillis
        var lease = SystemClock.elapsedRealtime() + leaseMillis
        var steps = 0
    }

    fun configure(route: Route) =
        with(route) {
            post("/debug/agent/start") {
                call.handleAgent<StartAgent, AgentSessionId> { start(it.packages) }
            }
            post("/debug/agent/observe") {
                call.handleAgent<AgentSessionId, AgentObservation> { request ->
                    run(request.sessionId) { executor.observe { checkCurrent(this) } }
                }
            }
            post("/debug/agent/act") {
                call.handleAgent<AgentStep, AgentActionResult> { request ->
                    run(request.sessionId) {
                        if (steps >= maxSteps) throw AgentRequestException("step_limit")
                        steps++
                        executor.execute(
                            request.action,
                            check = { checkCurrent(this) },
                            dispatch = { action ->
                                synchronized(lock) {
                                    checkCurrent(this)
                                    action()
                                }
                            },
                        )
                    }
                }
            }
            post("/debug/agent/heartbeat") {
                call.handleAgent<AgentSessionId, AgentStatus> { request ->
                    synchronized(lock) {
                        val current = find(request.sessionId)
                        current.lease = SystemClock.elapsedRealtime() + leaseMillis
                    }
                    AgentStatus("active")
                }
            }
            post("/debug/agent/stop") {
                call.handleAgent<AgentSessionId, AgentStatus> { request ->
                    synchronized(lock) {
                        if (session?.id == request.sessionId) stopSession()
                    }
                    AgentStatus("stopped")
                }
            }
        }

    fun publish() = synchronized(lock) { available = true }

    fun unpublish() {
        synchronized(lock) {
            available = false
            stopSession()
        }
    }

    private fun stopSession() {
        session = null
        active.value = false
        expiry?.cancel()
        expiry = null
        operation?.cancel()
    }

    private fun start(packages: Set<String>): AgentSessionId =
        synchronized(lock) {
            if (!available) throw AgentRequestException("service_unavailable")
            if (
                packages.isEmpty() ||
                    packages.size > 20 ||
                    packages.any { !it.matches(packagePattern) || it == app.packageName }
            ) {
                throw AgentRequestException("invalid_packages")
            }
            val now = SystemClock.elapsedRealtime()
            if (operation != null || session?.let { now < it.deadline && now < it.lease } == true) {
                throw AgentRequestException("session_busy")
            }
            val service =
                A11yService.instance ?: throw AgentRequestException("accessibility_unavailable")
            checkDevice(service)
            if (packages.any { service.packageManager.getLaunchIntentForPackage(it) == null }) {
                throw AgentRequestException("app_not_launchable")
            }
            val next = Session(service, AgentActionExecutor(service, packages, observationSalt))
            expiry?.cancel()
            session = next
            active.value = true
            expiry = scope.launch {
                while (true) {
                    val remaining =
                        synchronized(lock) {
                            if (session !== next) return@launch
                            val remaining =
                                minOf(next.deadline, next.lease) - SystemClock.elapsedRealtime()
                            if (remaining <= 0) {
                                stopSession()
                                return@launch
                            }
                            remaining
                        }
                    delay(remaining)
                }
            }
            AgentSessionId(next.id)
        }

    private fun find(id: String): Session {
        val current =
            session?.takeIf { it.id == id } ?: throw AgentRequestException("session_stopped")
        checkCurrent(current)
        return current
    }

    private fun checkCurrent(current: Session) =
        synchronized(lock) {
            if (session !== current) throw AgentRequestException("session_stopped")
            val now = SystemClock.elapsedRealtime()
            if (now >= current.deadline) throw AgentRequestException("deadline")
            if (now >= current.lease) throw AgentRequestException("lease_expired")
            checkDevice(current.service)
        }

    private fun checkDevice(service: A11yService) {
        val config = settings.value
        if (!config.useA11y || AndroidAutomationSessions.service !== service) {
            throw AgentRequestException("accessibility_unavailable")
        }
        // Connecting the real service enables the automation engine switch. The matching
        // switch controls subscription rules independently and leaves Accessibility available.
        if (config.enableMatch) {
            throw AgentRequestException("rule_matching_enabled")
        }
        val manager = app.getSystemService(NotificationManager::class.java)
        val notification = ForegroundNotificationKey.Debug
        if (
            !manager.areNotificationsEnabled() ||
                manager.getNotificationChannel(notification.channel.id)?.importance ==
                    NotificationManager.IMPORTANCE_NONE ||
                manager.activeNotifications.none { it.id == notification.id }
        ) {
            throw AgentRequestException("stop_notification_unavailable")
        }
    }

    private suspend fun <T> run(id: String, block: suspend Session.() -> T): T =
        withTimeout(10_000) {
            val job = currentCoroutineContext()[Job]!!
            val current =
                synchronized(lock) {
                    if (operation != null) throw AgentRequestException("operation_busy")
                    find(id).also { operation = job }
                }
            try {
                current.block()
            } finally {
                synchronized(lock) { operation = null }
            }
        }

    private companion object {
        val packagePattern = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
    }
}

private suspend inline fun <reified Request, reified Result> ApplicationCall.handleAgent(
    block: (Request) -> Result,
) {
    val length = request.headers[HttpHeaders.ContentLength]?.toIntOrNull()
    if (length == null || length !in 1..32_768) {
        respondText(
            Json.encodeToString(AgentStatus("invalid_body_size")),
            ContentType.Application.Json,
            HttpStatusCode.BadRequest,
        )
        return
    }
    val input =
        try {
            Json.decodeFromString<Request>(receiveText())
        } catch (_: SerializationException) {
            respondText(
                Json.encodeToString(AgentStatus("invalid_request")),
                ContentType.Application.Json,
                HttpStatusCode.BadRequest,
            )
            return
        }
    try {
        respondText(Json.encodeToString(block(input)), ContentType.Application.Json)
    } catch (error: AgentRequestException) {
        respondText(
            Json.encodeToString(AgentStatus(error.reason)),
            ContentType.Application.Json,
            HttpStatusCode.Conflict,
        )
    }
}
