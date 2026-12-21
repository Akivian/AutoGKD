package li.gkd.app.agent;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.graphics.Rect;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.function.Predicate;

import li.gkd.app.agent.AgentActionResult.Code;

/** Synchronous Android operations and preconditions used inside GKD's coroutine lane. */
public final class AndroidAgentActions {
    private final AgentNodeResolver nodes;
    private final AgentAppPackages packages;

    public AndroidAgentActions(AgentNodeResolver nodes, AgentAppPackages packages) {
        this.nodes = nodes;
        this.packages = packages;
    }

    public static final class NodeResolution {
        public final AccessibilityNodeInfo node;
        public final AgentActionResult failure;

        private NodeResolution(AccessibilityNodeInfo node, AgentActionResult failure) {
            this.node = node;
            this.failure = failure;
        }

        private static NodeResolution failed(Code code, String message) {
            return new NodeResolution(null, AgentActionResult.failure(code, message));
        }
    }

    @SuppressWarnings("deprecation")
    public NodeResolution resolveNode(AgentAction action, AccessibilityNodeInfo root,
                                      Predicate<AccessibilityNodeInfo> refresh) {
        AccessibilityNodeInfo mapped = nodes.resolve(action.observationId, action.nodeId, root);
        if (mapped == null) {
            return NodeResolution.failed(Code.NODE_NOT_FOUND, "Node ID or observation is unavailable");
        }
        // Refresh a copy. The observation module still owns its mapping.
        AccessibilityNodeInfo node = AccessibilityNodeInfo.obtain(mapped);
        if (!refresh.test(node)) {
            return NodeResolution.failed(Code.STALE_NODE, "Node could not be refreshed");
        }
        if (node.getWindowId() != root.getWindowId()
                || !TextUtils.equals(node.getPackageName(), root.getPackageName())) {
            return NodeResolution.failed(Code.STALE_NODE, "Node belongs to a different active window");
        }
        if (!TextUtils.equals(mapped.getViewIdResourceName(), node.getViewIdResourceName())
                || !TextUtils.equals(mapped.getClassName(), node.getClassName())
                || !TextUtils.equals(mapped.getText(), node.getText())
                || !TextUtils.equals(mapped.getContentDescription(), node.getContentDescription())) {
            return NodeResolution.failed(Code.STALE_NODE, "Node content has changed since observation");
        }
        Rect bounds = new Rect();
        node.getBoundsInScreen(bounds);
        if (!node.isVisibleToUser() || !node.isEnabled() || bounds.isEmpty()) {
            return NodeResolution.failed(Code.NODE_NOT_ACTIONABLE,
                    "Node is hidden, disabled or has empty bounds");
        }
        if (action.type == AgentAction.Type.INPUT
                && (!node.isEditable() || node.isPassword() || mapped.isPassword())) {
            return NodeResolution.failed(Code.NODE_NOT_ACTIONABLE, "Not a plain editable field");
        }
        if (action.type == AgentAction.Type.CLICK) {
            if (!node.isClickable() || node.isCheckable() || mapped.isCheckable()
                    || isToggleClass(node.getClassName())) {
                return NodeResolution.failed(Code.NODE_NOT_ACTIONABLE, "Not a safe navigation target");
            }
            // A clickable Settings row can toggle its child. The current resolver
            // cannot attest to a separate, navigation-only entry on each ROM.
            if (TextUtils.equals("com.android.settings", root.getPackageName())) {
                return NodeResolution.failed(Code.NODE_NOT_ACTIONABLE, "Settings entry is unverified");
            }
        }
        if (action.type == AgentAction.Type.LONG_PRESS && !node.isLongClickable()) {
            return NodeResolution.failed(Code.NODE_NOT_ACTIONABLE, "Node is not long-clickable");
        }
        return new NodeResolution(node, null);
    }

    private static boolean isToggleClass(CharSequence name) {
        String type = String.valueOf(name);
        return type.endsWith("Switch") || type.endsWith("SwitchCompat")
                || type.endsWith("ToggleButton") || type.endsWith("CheckBox")
                || type.endsWith("RadioButton") || type.endsWith("CompoundButton");
    }

    static AgentActionResult checkForeground(String expectedPackage, AccessibilityNodeInfo root) {
        if (root == null) {
            return AgentActionResult.failure(Code.SCREEN_UNAVAILABLE, "Active window root unavailable");
        }
        if (TextUtils.isEmpty(expectedPackage) || !TextUtils.equals(expectedPackage, root.getPackageName())) {
            return AgentActionResult.failure(Code.ACTION_REJECTED, "Expected foreground not confirmed");
        }
        return null;
    }

    public boolean setText(AccessibilityNodeInfo node, String text) {
        Bundle arguments = new Bundle();
        arguments.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments);
    }

    /** Success means startActivity accepted the request. Observe readiness separately. */
    public AgentActionResult openApp(Context context, String appName) {
        String packageName = packages.resolve(appName);
        if (packageName == null) {
            return AgentActionResult.failure(Code.PACKAGE_NOT_FOUND, "Unknown app alias or package name");
        }
        Intent intent = context.getPackageManager().getLaunchIntentForPackage(packageName);
        if (intent == null || intent.getComponent() == null
                || !packageName.equals(intent.getComponent().getPackageName())
                || (intent.getPackage() != null && !packageName.equals(intent.getPackage()))) {
            return AgentActionResult.failure(Code.PACKAGE_NOT_FOUND,
                    "App is not installed or has no launch activity");
        }
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return AgentActionResult.success();
        } catch (ActivityNotFoundException error) {
            return AgentActionResult.failure(Code.PACKAGE_NOT_FOUND, "Launch activity is unavailable");
        }
    }

    static boolean swipeInsideWindow(AgentAction action, AccessibilityNodeInfo root) {
        Rect bounds = new Rect();
        root.getBoundsInScreen(bounds);
        return bounds.contains(action.startX, action.startY)
                && bounds.contains(action.endX, action.endY);
    }

    public static boolean swipeInsideScreen(AgentAction action, int width, int height) {
        return action.startX >= 0 && action.startX < width
                && action.endX >= 0 && action.endX < width
                && action.startY >= 0 && action.startY < height
                && action.endY >= 0 && action.endY < height;
    }
}
