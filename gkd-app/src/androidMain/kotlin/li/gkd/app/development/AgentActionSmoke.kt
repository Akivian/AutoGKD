package li.gkd.app.development

import android.view.accessibility.AccessibilityNodeInfo
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.serialization.Serializable
import li.gkd.app.agent.AgentAction
import li.gkd.app.agent.AgentActionExecutor
import li.gkd.app.agent.AgentAppDiscovery
import li.gkd.app.agent.AgentNodeResolver
import li.gkd.app.agent.AndroidAgentActionBackend
import li.gkd.app.app
import li.gkd.app.app.AppInfoRepository
import li.gkd.app.matching.AndroidAutomationSessions
import li.gkd.app.matching.MatchingRuntime
import li.gkd.app.util.ScreenUtils

private const val fixturePackage = "li.gkd.a11y.fixture"
private const val smokeObservation = "agent-smoke"

@Serializable
private data class AgentSmokeResult(
    val success: Boolean,
    val code: String,
    val message: String,
    val elapsedMillis: Long,
)

/** Fixed, authenticated Debug-only sequence against the disposable accessibility fixture. */
fun Route.agentActionSmokeRoute() {
    val reader = MatchingRuntime.nodeReader
    val resolver = AgentNodeResolver { observationId, nodeId, root ->
        if (observationId != smokeObservation || root.packageName?.toString() != fixturePackage) {
            null
        } else {
            when (nodeId) {
                "n-root" -> root
                "n-click" -> findFixtureNode(root, "agent-click")
                "n-long" -> findFixtureNode(root, "agent-long")
                "n-input" -> findFixtureNode(root, "agent-input")
                else -> null
            }
        }
    }
    fun executor(expectedForeground: String) =
        AgentActionExecutor(
            AndroidAgentActionBackend(resolver, expectedForeground = expectedForeground),
        )
    post("/debug/android/agent-action-smoke/{step}") {
        val step = call.parameters["step"]
        val action =
            when (step) {
                "open" -> AgentAction.openApp(fixturePackage)
                "wait" -> AgentAction.waitFor(600)
                "click" -> AgentAction.click(smokeObservation, "n-click")
                "long" -> AgentAction.longPress(smokeObservation, "n-long")
                "input" -> AgentAction.input(smokeObservation, "n-input", "Agent 蓝牙")
                "stale" -> AgentAction.click("old-observation", "n-click")
                "reject" -> AgentAction.click(smokeObservation, "n-root")
                "swipe" -> {
                    val size = ScreenUtils.getSize()
                    AgentAction.swipe(
                        size.width / 2,
                        size.height * 4 / 5,
                        size.width / 2,
                        size.height * 2 / 5,
                        450,
                    )
                }
                "back" -> AgentAction.back()
                else -> {
                    call.respond(HttpStatusCode.BadRequest, "Unknown fixture action")
                    return@post
                }
            }
        if (step == "swipe" || step == "back") {
            val root = reader.query {
                reader.read(name = "AgentSmokeRoot") { AndroidAutomationSessions.getRoot() }
            }
            if (root?.packageName?.toString() != fixturePackage) {
                call.respond(HttpStatusCode.Conflict, "Fixture is not the active window")
                return@post
            }
        }
        // OPEN_APP starts from whatever window is in front, so it binds that package instead of the
        // fixture.
        val bound =
            if (step == "open") {
                reader
                    .query {
                        reader.read(name = "AgentSmokeRoot") { AndroidAutomationSessions.getRoot() }
                    }
                    ?.packageName
                    ?.toString()
            } else {
                fixturePackage
            }
        if (bound == null) {
            call.respond(HttpStatusCode.Conflict, "No active window to bind")
            return@post
        }
        val result = executor(bound).execute(action)
        call.respond(
            AgentSmokeResult(
                result.isSuccess,
                result.code.name,
                result.message,
                result.elapsedMillis,
            ),
        )
    }
    get("/debug/android/agent-app-candidates") {
        val snapshot = AppInfoRepository.snapshot
        if (snapshot == null) {
            call.respond(HttpStatusCode.ServiceUnavailable, "App catalog is not loaded")
            return@get
        }
        call.respond(
            AgentAppDiscovery.candidates(snapshot.inventory, app).map {
                AgentCandidateResult(it.label, it.packageName)
            },
        )
    }
}

@Serializable private data class AgentCandidateResult(val label: String, val packageName: String)

private fun findFixtureNode(
    root: AccessibilityNodeInfo,
    description: String,
): AccessibilityNodeInfo? {
    val reader = MatchingRuntime.nodeReader
    val pending = ArrayDeque<AccessibilityNodeInfo>()
    pending.add(root)
    var checked = 0
    while (pending.isNotEmpty() && checked++ < 128) {
        val node = pending.removeFirst()
        if (node.contentDescription?.toString() == description) return node
        for (index in 0 until node.childCount) {
            reader.read(name = "AgentSmokeChild") { node.getChild(index) }?.let(pending::add)
        }
    }
    return null
}
