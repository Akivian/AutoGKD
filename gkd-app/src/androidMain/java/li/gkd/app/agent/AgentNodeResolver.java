package li.gkd.app.agent;

import android.view.accessibility.AccessibilityNodeInfo;

/** Resolve a current observation's short ID to its real accessibility node.
 * Return null for an unknown node or an observation that is no longer current.
 */
@FunctionalInterface
public interface AgentNodeResolver {
    AccessibilityNodeInfo resolve(String observationId, String nodeId);
}
