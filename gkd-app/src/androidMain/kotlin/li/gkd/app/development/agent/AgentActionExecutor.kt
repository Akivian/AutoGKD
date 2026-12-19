package li.gkd.app.development.agent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import java.security.MessageDigest
import java.util.IdentityHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import li.gkd.app.app.AppInfoRepository
import li.gkd.app.matching.AndroidAutomationSessions
import li.gkd.app.matching.MatchWork
import li.gkd.app.matching.MatchingRuntime
import li.gkd.app.matching.action.awaitGesture
import li.gkd.app.matching.query.MatchNodeReadUnavailable
import li.gkd.app.service.A11yService

private val nodeActions =
    mapOf(
        AgentActionType.click to AccessibilityNodeInfo.ACTION_CLICK,
        AgentActionType.long_press to AccessibilityNodeInfo.ACTION_LONG_CLICK,
        AgentActionType.set_text to AccessibilityNodeInfo.ACTION_SET_TEXT,
        AgentActionType.scroll_forward to AccessibilityNodeInfo.ACTION_SCROLL_FORWARD,
        AgentActionType.scroll_backward to AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD,
    )

class AgentActionExecutor(
    private val service: A11yService,
    private val packages: Set<String>,
    private val observationSalt: String,
) {
    private data class Capture(
        val observation: AgentObservation,
        val targets: List<Pair<AgentUiNode, AccessibilityNodeInfo>> = emptyList(),
        val occlusions: List<AgentBounds> = emptyList(),
        val launchAllowed: Boolean = false,
    )

    private data class DispatchResult(
        val response: AgentActionResult,
        val destination: String? = null,
    )

    suspend fun observe(check: () -> Unit): AgentObservation {
        check()
        return capture().observation.also { check() }
    }

    suspend fun execute(
        action: AgentAction,
        check: () -> Unit,
        dispatch: (() -> Boolean) -> Boolean,
    ): AgentActionResult {
        if (action.type == AgentActionType.wait) {
            check()
            val millis =
                action.millis?.takeIf { it in 1..3_000 }
                    ?: return AgentActionResult("invalid_action", observe(check))
            delay(millis)
            return AgentActionResult("executed", observe(check))
        }
        val submitted =
            try {
                dispatchAction(action, check, dispatch)
            } catch (_: CancellationException) {
                currentCoroutineContext().ensureActive()
                return AgentActionResult("execution_interrupted", observe(check))
            }
        if (submitted.response.status != "executed") return submitted.response
        // A successful action may itself invalidate the matching run by changing foreground.
        // Observe the resulting window after releasing the shared input lane.
        delay(200)
        var observation = observe(check)
        val destination = submitted.destination
        if (destination != null) {
            withTimeoutOrNull(2_500) {
                while (observation.packageName != destination || observation.status != "ready") {
                    delay(150)
                    observation = observe(check)
                }
            }
            if (observation.packageName != destination || observation.status != "ready") {
                return AgentActionResult("launch_unconfirmed", observation)
            }
        } else {
            val before = submitted.response.observation
            withTimeoutOrNull(750) {
                while (
                    observation.status == "window_unavailable" ||
                        (observation.windowId == before.windowId && observation.tree == before.tree)
                ) {
                    delay(120)
                    observation = observe(check)
                }
            }
        }
        return AgentActionResult("executed", observation)
    }

    private suspend fun dispatchAction(
        action: AgentAction,
        check: () -> Unit,
        dispatch: (() -> Boolean) -> Boolean,
    ): DispatchResult = coordinated {
        check()
        val before = capture()
        fun result(
            status: String,
            candidates: List<String> = emptyList(),
            destination: String? = null,
        ) = DispatchResult(AgentActionResult(status, before.observation, candidates), destination)

        if (action.type == AgentActionType.launch) {
            if (!before.launchAllowed) return@coordinated result("out_of_scope")
            val target =
                action.app?.takeIf { it.isNotBlank() }
                    ?: return@coordinated result("invalid_action")
            val catalog = AppInfoRepository.snapshot?.apps.orEmpty()
            val candidates =
                if (target in packages) listOf(target)
                else
                    packages.filter { catalog[it]?.name.equals(target, ignoreCase = true) }.sorted()
            if (candidates.size > 1) return@coordinated result("ambiguous_app", candidates)
            val intent =
                candidates.singleOrNull()?.let(service.packageManager::getLaunchIntentForPackage)
                    ?: return@coordinated result("app_not_launchable")
            ensureCurrent()
            check()
            try {
                dispatch {
                    service.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    true
                }
            } catch (_: ActivityNotFoundException) {
                return@coordinated result("app_not_launchable")
            } catch (_: SecurityException) {
                return@coordinated result("action_rejected")
            }
            return@coordinated result("executed", destination = candidates.single())
        }
        if (before.observation.status != "ready")
            return@coordinated result(before.observation.status)
        if (action.observationId != before.observation.observationId)
            return@coordinated result("stale_target")
        ensureCurrent()
        check()
        val accepted =
            when (action.type) {
                AgentActionType.back ->
                    dispatch {
                        service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                    }
                AgentActionType.home ->
                    dispatch {
                        service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
                    }
                AgentActionType.tap,
                AgentActionType.swipe -> {
                    val x = action.x ?: return@coordinated result("invalid_action")
                    val y = action.y ?: return@coordinated result("invalid_action")
                    val tap = action.type == AgentActionType.tap
                    val endX =
                        if (tap) x else action.endX ?: return@coordinated result("invalid_action")
                    val endY =
                        if (tap) y else action.endY ?: return@coordinated result("invalid_action")
                    val duration = if (tap) 70L else action.millis ?: 300L
                    val bounds = requireNotNull(before.observation.bounds)
                    if (
                        duration !in 1..1_000 ||
                            !bounds.contains(x, y) ||
                            !bounds.contains(endX, endY)
                    ) {
                        return@coordinated result("invalid_coordinates")
                    }
                    val gesture =
                        Rect(minOf(x, endX), minOf(y, endY), maxOf(x, endX) + 1, maxOf(y, endY) + 1)
                    if (
                        before.occlusions.any {
                            Rect.intersects(gesture, Rect(it.left, it.top, it.right, it.bottom))
                        }
                    ) {
                        return@coordinated result("obscured_coordinates")
                    }
                    val path =
                        Path().apply {
                            moveTo(x.toFloat(), y.toFloat())
                            if (!tap) lineTo(endX.toFloat(), endY.toFloat())
                        }
                    val stroke = GestureDescription.StrokeDescription(path, 0, duration)
                    // A single stroke has a system-owned UP, even if the user stops this run.
                    service.awaitGesture(
                        GestureDescription.Builder().addStroke(stroke).build(),
                        dispatch,
                    )
                }
                else -> {
                    val index =
                        action.node?.takeIf { it > 0 }
                            ?: return@coordinated result("invalid_action")
                    val (target, node) =
                        before.targets.getOrNull(index - 1)
                            ?: return@coordinated result("stale_target")
                    val id = nodeActions.getValue(action.type)
                    if (action.type.name !in target.actions)
                        return@coordinated result("unsupported_node_action")
                    val args =
                        if (action.type == AgentActionType.set_text) {
                            val text =
                                action.text?.takeIf { it.length <= 4_000 }
                                    ?: return@coordinated result("invalid_action")
                            Bundle().apply {
                                putCharSequence(
                                    AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                                    text,
                                )
                            }
                        } else null
                    if (
                        !node.refresh() ||
                            node.window?.isActive != true ||
                            describe(node, emptyList()) != target.copy(children = emptyList())
                    ) {
                        return@coordinated result("stale_target")
                    }
                    ensureCurrent()
                    check()
                    dispatch { node.performAction(id, args) }
                }
            }
        check()
        result(if (accepted) "executed" else "action_rejected")
    }

    private suspend fun <T> coordinated(block: suspend MatchWork.() -> T): T =
        MatchingRuntime.coordinator.execute(service, block)

    private suspend fun capture(): Capture {
        val reader = MatchingRuntime.nodeReader
        return try {
            reader.query {
                reader.read(timeoutMillis = 2_000, name = "AgentWindow") { readWindow() }
            }
        } catch (_: MatchNodeReadUnavailable) {
            Capture(AgentObservation("window_unavailable"))
        } catch (_: SecurityException) {
            Capture(AgentObservation("window_unavailable"))
        }
    }

    private fun readWindow(): Capture {
        if (service.getSystemService(KeyguardManager::class.java).isKeyguardLocked) {
            return Capture(AgentObservation("device_locked"))
        }
        val root =
            AndroidAutomationSessions.getRoot(service)
                ?: return Capture(AgentObservation("window_unavailable"))
        val windows = service.windows
        val window =
            windows.firstOrNull { it.id == root.windowId && it.isActive }
                ?: return Capture(AgentObservation("window_unavailable"))
        val pkg =
            root.packageName?.toString() ?: return Capture(AgentObservation("window_unavailable"))
        if (pkg !in packages) {
            val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val launcher =
                service.packageManager.resolveActivity(home, 0)?.activityInfo?.packageName
            return if (pkg == launcher || pkg == service.packageName) {
                Capture(AgentObservation("launch_available"), launchAllowed = true)
            } else {
                Capture(AgentObservation("out_of_scope"))
            }
        }
        val bounds = Rect().also(window::getBoundsInScreen).toAgentBounds()
        val occlusions =
            windows
                .filter { it.layer > window.layer }
                .map { Rect().also(it::getBoundsInScreen).toAgentBounds() }
        val nodes = IdentityHashMap<AgentUiNode, AccessibilityNodeInfo>()
        var remaining = 1_000
        var truncated = false
        fun visit(node: AccessibilityNodeInfo, depth: Int): AgentUiNode? {
            if (remaining == 0 || depth > 40) {
                truncated = true
                return null
            }
            remaining--
            if (
                !node.isVisibleToUser ||
                    node.packageName?.toString() != pkg ||
                    node.windowId != window.id
            )
                return null
            val children = buildList {
                val childCount = if (node.isPassword) 0 else node.childCount
                for (index in 0 until childCount) {
                    if (remaining == 0) {
                        truncated = true
                        break
                    }
                    node.getChild(index)?.let { visit(it, depth + 1) }?.let(::add)
                }
            }
            return describe(node, children).also { nodes[it] = node }
        }
        val tree =
            visit(root, 0)
                ?: return Capture(
                    AgentObservation("empty_tree", packageName = pkg),
                    launchAllowed = true,
                )
        val compact = UiTreeCompressor.compress(tree)
        val fingerprint =
            MessageDigest.getInstance("SHA-256")
                .digest(
                    "$observationSalt|${service.matchHost.connectionId}|$pkg|${window.id}|$bounds|$occlusions|$tree"
                        .toByteArray(),
                )
                .joinToString("") { "%02x".format(it) }
        val observation =
            AgentObservation(
                "ready",
                fingerprint,
                pkg,
                window.id,
                bounds,
                compact.text,
                compact.truncated || truncated,
            )
        return Capture(
            observation,
            compact.targets.map { it to nodes.getValue(it) },
            occlusions,
            launchAllowed = true,
        )
    }
}

private fun Rect.toAgentBounds() = AgentBounds(left, top, right, bottom)

private fun describe(node: AccessibilityNodeInfo, children: List<AgentUiNode>): AgentUiNode {
    val password = node.isPassword
    val actions = node.actionList.map { it.id }.toSet()
    return AgentUiNode(
        role = node.className?.toString()?.substringAfterLast('.')?.take(80) ?: "View",
        label =
            if (password) ""
            else
                listOf(node.contentDescription, node.text)
                    .mapNotNull { it?.take(512)?.toString()?.takeIf(String::isNotBlank) }
                    .distinct()
                    .joinToString(" "),
        resourceId = node.viewIdResourceName.orEmpty().takeLast(160),
        state =
            buildList {
                if (password) add("password")
                if (!node.isEnabled) add("disabled")
                if (node.isCheckable) add(checkedState(node))
                if (node.isSelected) add("selected")
                if (node.isFocused) add("focused")
            },
        actions =
            nodeActions
                .filter { (type, id) ->
                    node.isEnabled &&
                        id in actions &&
                        (type != AgentActionType.set_text || (node.isEditable && !password))
                }
                .keys
                .map { it.name },
        bounds = Rect().also(node::getBoundsInScreen).toAgentBounds(),
        children = children,
    )
}

@Suppress("DEPRECATION")
private fun checkedState(node: AccessibilityNodeInfo): String =
    if (Build.VERSION.SDK_INT >= 36) {
        when (node.checked) {
            AccessibilityNodeInfo.CHECKED_STATE_TRUE -> "checked"
            AccessibilityNodeInfo.CHECKED_STATE_PARTIAL -> "partially_checked"
            else -> "unchecked"
        }
    } else if (node.isChecked) "checked" else "unchecked"
