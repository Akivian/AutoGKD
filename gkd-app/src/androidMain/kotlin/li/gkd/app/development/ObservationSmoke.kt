package li.gkd.app.development

import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import li.gkd.app.agent.AgentAction
import li.gkd.app.agent.AgentActionExecutor
import li.gkd.app.agent.AndroidAgentActionBackend
import li.gkd.app.agent.observation.AndroidObservation

/** Only the fixture's click button is eligible. Never export screen text. */
fun Route.observationSmokeRoute() {
    post("/debug/android/observation-smoke") {
        val observation = AndroidObservation()
        val frame = observation.observe(maxNodes = 512, maxTargets = 64, maxChars = 8000)
        if (frame.failure != null || frame.packageName != "li.gkd.a11y.fixture") {
            call.respond(HttpStatusCode.Conflict, frame.failure?.name ?: "Wrong foreground app")
            return@post
        }
        val lines = frame.modelText.lines()
        val id = frame.nodeIds.singleOrNull { key ->
            lines.any { it.equals("[$key] click \"Click target\"", ignoreCase = true) }
        }
        if (id == null) {
            call.respond(HttpStatusCode.Conflict, "No unique fixture click target")
            return@post
        }
        val executor = AgentActionExecutor(AndroidAgentActionBackend(observation))
        val click = AgentAction.click(frame.observationId, id)
        val result = executor.execute(click)
        call.respond(
            mapOf(
                "nodeId" to id,
                "targetCount" to frame.targetCount.toString(),
                "code" to result.code.name,
                "elapsedMillis" to result.elapsedMillis.toString(),
            )
        )
    }
}
