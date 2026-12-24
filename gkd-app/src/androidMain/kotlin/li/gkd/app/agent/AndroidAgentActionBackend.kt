package li.gkd.app.agent

import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import li.gkd.app.agent.AgentActionResult.Code
import li.gkd.app.app
import li.gkd.app.matching.AndroidAutomationSession
import li.gkd.app.matching.AndroidAutomationSessions
import li.gkd.app.matching.MatchWork
import li.gkd.app.matching.MatchingRuntime
import li.gkd.app.matching.action.ActionPerformer
import li.gkd.app.matching.action.performActionBack
import li.gkd.app.matching.query.MatchNodeReadUnavailable
import li.gkd.app.model.ActionResult
import li.gkd.app.model.GkdAction
import li.gkd.app.subscription.RawSubscription
import li.gkd.app.util.ScreenUtils

/** Android adapter backed by the existing GKD input lane and action performers. */
class AndroidAgentActionBackend(
    nodes: AgentNodeResolver,
    packages: AgentAppPackages = AgentAppPackages(emptyMap()),
    private val expectedForeground: String? = null,
) : AgentActionBackend {
    private val android = AndroidAgentActions(nodes, packages)

    override suspend fun dispatch(action: AgentAction): AgentActionResult {
        val service = AndroidAutomationSessions.service
            ?: return failure(Code.SERVICE_UNAVAILABLE, "No active Android automation session")
        return try {
            MatchingRuntime.coordinator.execute(service) {
                ensureCurrent()
                withContext(Dispatchers.IO) {
                    ensureCurrent()
                    when (action.type) {
                        AgentAction.Type.BACK -> dispatchBack(service)
                        AgentAction.Type.OPEN_APP -> {
                            val failure = expectedForeground?.let {
                                AndroidAgentActions.checkForeground(it, readRoot(service))
                            }
                            currentCoroutineContext().ensureActive()
                            failure ?: android.openApp(app, action.appName)
                        }
                        AgentAction.Type.SWIPE -> dispatchSwipe(action, service)
                        AgentAction.Type.CLICK,
                        AgentAction.Type.LONG_PRESS,
                        AgentAction.Type.INPUT -> dispatchNode(action, service)
                        AgentAction.Type.WAIT ->
                            failure(Code.INVALID_ARGUMENT, "Wait is handled by AgentActionExecutor")
                    }
                }
            }
        } catch (error: MatchNodeReadUnavailable) {
            currentCoroutineContext().ensureActive()
            failure(Code.NODE_READ_UNAVAILABLE, error.reason.wireValue)
        } catch (error: IllegalStateException) {
            when (error.message) {
                "Matching engine is busy" -> failure(Code.BUSY, "GKD input lane is occupied")
                "Service session is unavailable" -> failure(Code.SERVICE_UNAVAILABLE, "Automation session is unavailable")
                else -> throw error
            }
        }
    }

    private suspend fun MatchWork.dispatchSwipe(
        action: AgentAction,
        service: AndroidAutomationSession,
    ): AgentActionResult {
        val screen = ScreenUtils.getSize()
        if (!AndroidAgentActions.swipeInsideScreen(action, screen.width, screen.height)) {
            return failure(Code.OUT_OF_BOUNDS, "Swipe exceeds screen bounds")
        }
        val root = readRoot(service)
            ?: return failure(Code.SCREEN_UNAVAILABLE, "Active window root unavailable")
        AndroidAgentActions.checkForeground(expectedForeground, root)?.let { return it }
        if (!AndroidAgentActions.swipeInsideWindow(action, root)) {
            return failure(Code.OUT_OF_BOUNDS, "Swipe exceeds active window bounds")
        }
        val swipe = RawSubscription.SwipeArg(
            absolutePosition(action.startX, action.startY),
            absolutePosition(action.endX, action.endY),
            action.durationMillis,
        )
        return runPerformer(root, ActionPerformer.Swipe, swipe)
    }

    private suspend fun MatchWork.dispatchNode(
        action: AgentAction,
        service: AndroidAutomationSession,
    ): AgentActionResult {
        val root = readRoot(service)
            ?: return failure(Code.SCREEN_UNAVAILABLE, "Active window root unavailable")
        val reader = MatchingRuntime.nodeReader
        val resolution = reader.query {
            android.resolveNode(action, root) { copy ->
                reader.read(name = "AgentRefresh", runId = id, rule = "agent") {
                    copy.refresh()
                }
            }
        }
        resolution.failure?.let { return it }
        val node = checkNotNull(resolution.node)
        return when (action.type) {
            AgentAction.Type.INPUT -> setText(node, action.text)
            AgentAction.Type.LONG_PRESS -> runPerformer(node, ActionPerformer.LongClickNode)
            AgentAction.Type.CLICK -> runPerformer(node, ActionPerformer.ClickNode)
            else -> failure(Code.INVALID_ARGUMENT, "Action does not target a node")
        }
    }

    private suspend fun MatchWork.readRoot(service: AndroidAutomationSession): AccessibilityNodeInfo? {
        val reader = MatchingRuntime.nodeReader
        return reader.query {
            reader.read(name = "Root", runId = id, rule = "agent") {
                AndroidAutomationSessions.getRoot(service)
            }
        }
    }

    private suspend fun MatchWork.runPerformer(
        node: AccessibilityNodeInfo,
        performer: ActionPerformer,
        swipe: RawSubscription.SwipeArg? = null,
    ): AgentActionResult {
        val props = GkdAction(selector = "", action = performer.action, swipeArg = swipe)
        val result = performAction(props) {
            performer.perform(node, props, MatchingRuntime.coordinator.diagnostics.enabled)
        }
        return result.asAgentResult()
    }

    private suspend fun MatchWork.dispatchBack(service: AndroidAutomationSession): AgentActionResult {
        AndroidAgentActions.checkForeground(expectedForeground, readRoot(service))?.let { return it }
        currentCoroutineContext().ensureActive()
        return performAction(GkdAction(selector = "", action = "back")) {
            ActionResult(action = "back", result = performActionBack())
        }.asAgentResult()
    }

    private suspend fun MatchWork.setText(
        node: AccessibilityNodeInfo,
        text: String,
    ): AgentActionResult {
        return performAction(GkdAction(selector = "", action = "agentInput")) {
            ActionResult("agentInput", android.setText(node, text))
        }.asAgentResult()
    }

    private fun absolutePosition(x: Int, y: Int): RawSubscription.Position =
        RawSubscription.Position(null, null, null, null, x.toString(), y.toString())

    private fun ActionResult.asAgentResult(): AgentActionResult =
        when {
            result -> AgentActionResult.success()
            coordinateError != null -> failure(Code.OUT_OF_BOUNDS, outcomeReason)
            else -> failure(Code.ACTION_REJECTED, outcomeReason)
        }

    private fun failure(code: Code, message: String): AgentActionResult =
        AgentActionResult.failure(code, message)
}
