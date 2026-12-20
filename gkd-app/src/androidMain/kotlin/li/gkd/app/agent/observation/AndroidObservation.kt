package li.gkd.app.agent.observation

import android.view.accessibility.AccessibilityNodeInfo
import li.gkd.app.agent.AgentNodeResolver
import li.gkd.app.matching.AndroidAutomationSessions
import li.gkd.app.matching.MatchingRuntime

/** Owned by one serial task. Bind observationId when sending the request, before waiting. */
class AndroidObservation : AgentNodeResolver {
    private var session: ObservationSession<AccessibilityNodeInfo>? = null

    suspend fun observe(maxNodes: Int, maxTargets: Int, maxChars: Int): ObservationSession.Result {
        session = null
        val service = AndroidAutomationSessions.service
            ?: return ObservationSession.Result(ObservationSession.Failure.NO_SERVICE)
        val reader = MatchingRuntime.nodeReader
        val nodes = AndroidNodes { node, index -> reader.read { node.getChild(index) } }
        val pending = ObservationSession(nodes)
        val result = reader.query {
            val root = reader.read { AndroidAutomationSessions.getRoot(service) }
            pending.observe(service.matchHost.connectionId, root, maxNodes, maxTargets, maxChars)
        }
        if (service !== AndroidAutomationSessions.service) {
            return ObservationSession.Result(ObservationSession.Failure.PAGE_CHANGED)
        }
        if (result.failure == null) session = pending
        return result
    }

    fun invalidate(observationId: String) {
        session?.invalidate(observationId)
    }

    /** Called inside Action's reader.query, using its root. The caller must gate actions to CLICK. */
    override fun resolve(
        observationId: String,
        nodeId: String,
        root: AccessibilityNodeInfo,
    ): AccessibilityNodeInfo? {
        val service = AndroidAutomationSessions.service
        if (service == null) {
            invalidate(observationId)
            return null
        }
        val target = session?.resolveCurrent(
            observationId, nodeId, root, service.matchHost.connectionId,
        )
        return target?.takeIf { service === AndroidAutomationSessions.service }
    }
}
