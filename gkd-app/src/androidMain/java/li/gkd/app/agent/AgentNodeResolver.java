package li.gkd.app.agent;

import android.view.accessibility.AccessibilityNodeInfo;

/** Resolve a current observation's short ID against the supplied active window root.
 * Return null if the observation is outdated or its target cannot be identified
 * in that tree. Platform reads during resolution must use GKD's shared node reader.
 */
@FunctionalInterface
public interface AgentNodeResolver {
    AccessibilityNodeInfo resolve(String observationId, String nodeId, AccessibilityNodeInfo root);
}
