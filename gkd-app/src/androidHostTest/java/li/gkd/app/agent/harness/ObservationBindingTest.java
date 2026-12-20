package li.gkd.app.agent.harness;

import android.app.Application;
import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.Collections;
import java.util.concurrent.atomic.AtomicReference;

import li.gkd.app.agent.AgentAction;
import li.gkd.app.agent.AgentActionResult;
import li.gkd.app.agent.AgentAppPackages;
import li.gkd.app.agent.AndroidAgentActions;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

/** Exercise the actual parser-to-resolver contract with the same short ID on two screens. */
@SuppressWarnings("deprecation")
@RunWith(RobolectricTestRunner.class)
@Config(sdk = {26, 33}, application = Application.class, manifest = Config.NONE)
public class ObservationBindingTest {
    private static final String PACKAGE = "li.gkd.a11y.fixture";
    private static final String CLICK = "{\"action\":\"click\",\"nodeId\":\"n1\"}";

    private static AgentAction decide(String id, String label) {
        HarnessObservation screen = new HarnessObservation(id, PACKAGE, "[n1] " + label,
                Collections.singleton("n1"), 0, 0, 480, 800);
        AgentTask task = new AgentTask("Click target", Collections.singleton(PACKAGE),
                Collections.singleton(AgentAction.Type.CLICK));
        return ((AgentDecision.Act) DecisionParser.parse(CLICK, screen, task)).action;
    }

    @Test
    public void lateDecisionCannotUseReassignedNodeAndFreshDecisionStillRequiresRefresh() {
        AgentAction old = decide("obs-1", "Old target");
        AccessibilityNodeInfo root = AccessibilityNodeInfo.obtain();
        root.setPackageName(PACKAGE);
        AccessibilityNodeInfo current = AccessibilityNodeInfo.obtain();
        current.setPackageName(PACKAGE);
        current.setText("Click target");
        current.setBoundsInScreen(new Rect(10, 10, 200, 70));
        current.setEnabled(true);
        current.setVisibleToUser(true);
        current.setClickable(true);

        // Observation owns the mapping. Only the new generation can resolve n1 now.
        AtomicReference<String> frame = new AtomicReference<>("obs-2");
        AndroidAgentActions actions = new AndroidAgentActions((observation, node, activeRoot) -> {
            assertSame(root, activeRoot);
            String id = frame.get();
            if (id == null || !id.equals(observation)) return null;
            frame.set(null);
            return "n1".equals(node) ? current : null;
        }, new AgentAppPackages(Collections.emptyMap()));

        assertEquals(AgentActionResult.Code.NODE_NOT_FOUND,
                actions.resolveNode(old, root, AccessibilityNodeInfo::refresh).failure.code);
        AgentAction fresh = decide("obs-2", "Click target");
        assertEquals(AgentActionResult.Code.STALE_NODE, actions.resolveNode(fresh, root, copy -> {
            copy.setText("Changed after mapping");
            return true;
        }).failure.code);
        assertEquals(AgentActionResult.Code.NODE_NOT_FOUND,
                actions.resolveNode(fresh, root, AccessibilityNodeInfo::refresh).failure.code);
        frame.set("obs-3");
        AgentAction reconsidered = decide("obs-3", "Click target");
        AndroidAgentActions.NodeResolution result =
                actions.resolveNode(reconsidered, root, AccessibilityNodeInfo::refresh);
        assertNull(result.failure);
        assertEquals("Click target", result.node.getText().toString());
    }
}
