package li.gkd.app.agent.observation;

import android.app.Application;
import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.Collections;
import li.gkd.app.agent.AgentAction;
import li.gkd.app.agent.AgentActionResult;
import li.gkd.app.agent.AgentAppPackages;
import li.gkd.app.agent.AndroidAgentActions;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;

@SuppressWarnings("deprecation")
@RunWith(RobolectricTestRunner.class)
@Config(sdk = {26, 33}, application = Application.class, manifest = Config.NONE)
public class ObservationActionTest {
    // Robolectric supplies local children. No service or Binder is running.
    private final AndroidNodes nodes = AccessibilityNodeInfo::getChild;
    private final ObservationSession<AccessibilityNodeInfo> session = new ObservationSession<>(nodes);
    private final AndroidAgentActions actions = new AndroidAgentActions(
            (id, key, root) -> session.resolveCurrent(id, key, root, 7),
            new AgentAppPackages(Collections.emptyMap()));
    private int refreshes;

    private static AccessibilityNodeInfo node(String text, boolean clickable) {
        AccessibilityNodeInfo n = AccessibilityNodeInfo.obtain();
        n.setPackageName("demo.settings");
        n.setClassName(clickable ? "android.widget.Button" : "android.widget.TextView");
        n.setText(text);
        n.setBoundsInScreen(new Rect(0, 0, 200, 100));
        n.setVisibleToUser(true);
        n.setEnabled(true);
        n.setClickable(clickable);
        return n;
    }

    private static AccessibilityNodeInfo screen(String label) {
        AccessibilityNodeInfo root = node("设置", false);
        AccessibilityNodeInfo row = node(null, true);
        row.setViewIdResourceName("demo.settings:id/row");
        Shadows.shadowOf(row).addChild(node(label, false));
        Shadows.shadowOf(root).addChild(row);
        Shadows.shadowOf(root).addChild(node("蓝牙", true));
        return root;
    }

    private AgentAction observe(String label) {
        ObservationSession.Result result = session.observe(7, screen(label), 10, 2, 100);
        assertNull(result.failure);
        assertTrue(result.nodeIds.contains("1"));
        return AgentAction.click(result.observationId, "1");
    }

    private AndroidAgentActions.NodeResolution resolve(AgentAction action, AccessibilityNodeInfo root) {
        return actions.resolveNode(action, root, copy -> {
            refreshes++;
            return copy.refresh();
        });
    }

    @Test public void currentParentIsRefreshedOnlyOnce() {
        AgentAction click = observe("网络");
        AccessibilityNodeInfo current = screen("网络");
        AndroidAgentActions.NodeResolution result = resolve(click, current);
        assertNull(result.failure);
        assertEquals("demo.settings:id/row", result.node.getViewIdResourceName());
        assertTrue(result.node.isClickable());
        assertNull(result.node.getText());
        assertEquals(AgentActionResult.Code.NODE_NOT_FOUND, resolve(click, current).failure.code);
        assertEquals(1, refreshes);
    }

    @Test public void foreignPackageCannotBeOfferedAsAnExecutableTarget() {
        AccessibilityNodeInfo root = node("设置", false);
        AccessibilityNodeInfo foreign = node("外部按钮", true);
        foreign.setPackageName("other.package");
        Shadows.shadowOf(root).addChild(foreign);
        Shadows.shadowOf(root).addChild(node("网络", true));
        ObservationSession.Result frame = session.observe(7, root, 10, 1, 100);
        assertEquals("app=demo.settings truncated=false\ntext \"设置\"\n[1] click \"网络\"",
                frame.modelText);
        assertNull(resolve(AgentAction.click(frame.observationId, "1"), root).failure);
    }

    @Test public void unchangedToggleIsDispatchableOnceAndObservationCannotBeReplayed() {
        AccessibilityNodeInfo toggle = node("Bluetooth", true);
        toggle.setCheckable(true);
        ObservationSession.Result frame = session.observe(7, toggle, 10, 1, 100);
        AgentAction click = AgentAction.click(frame.observationId, "1");
        assertNull(resolve(click, toggle).failure);
        assertEquals(AgentActionResult.Code.NODE_NOT_FOUND, resolve(click, toggle).failure.code);
        assertEquals(1, refreshes);
    }

    @Test public void oneFrameAuthorizesOnlyOneNodeAction() {
        ObservationSession.Result frame = session.observe(7, screen("网络"), 10, 2, 100);
        assertEquals(new java.util.HashSet<>(java.util.Arrays.asList("1", "2")), frame.nodeIds);
        AccessibilityNodeInfo current = screen("网络");
        assertNull(resolve(AgentAction.click(frame.observationId, "1"), current).failure);
        assertEquals(AgentActionResult.Code.NODE_NOT_FOUND,
                resolve(AgentAction.longPress(frame.observationId, "2"), current).failure.code);
        assertEquals(1, refreshes);
    }

    @Test public void nodeActionIsNotDispatchedAfterForegroundSwitch() {
        ObservationSession.Result frame = session.observe(7, node("网络", true), 10, 1, 100);
        AccessibilityNodeInfo other = node("网络", true);
        other.setPackageName("other.app");
        assertEquals(AgentActionResult.Code.NODE_NOT_FOUND,
                resolve(AgentAction.click(frame.observationId, "1"), other).failure.code);
        assertEquals(0, refreshes);
    }

    @Test public void checkStateChangesModelTextAndInvalidatesOldClick() {
        AccessibilityNodeInfo toggle = node("蓝牙", true);
        toggle.setCheckable(true);
        toggle.setChecked(false);
        ObservationSession.Result off = session.observe(7, toggle, 10, 1, 100);
        assertEquals("app=demo.settings truncated=false\n[1] click \"蓝牙\" checked=false", off.modelText);
        toggle.setChecked(true);
        assertEquals(AgentActionResult.Code.NODE_NOT_FOUND,
                resolve(AgentAction.click(off.observationId, "1"), toggle).failure.code);
        assertEquals(0, refreshes);
        ObservationSession.Result on = session.observe(7, toggle, 10, 1, 100);
        assertEquals("app=demo.settings truncated=false\n[1] click \"蓝牙\" checked=true", on.modelText);
        assertEquals(off.nodeIds, on.nodeIds);
        ObservationSession.Result cut = session.observe(7, toggle, 10, 1, on.modelText.length() - 1);
        assertEquals("app=demo.settings truncated=true", cut.modelText);
        assertTrue(cut.nodeIds.isEmpty());
    }

    @Test public void checkStateDoesNotCreateOrDisambiguateTargets() {
        AccessibilityNodeInfo root = node(null, false);
        for (boolean checked : new boolean[]{false, true}) {
            AccessibilityNodeInfo item = node("同步", true);
            item.setCheckable(true);
            item.setChecked(checked);
            Shadows.shadowOf(root).addChild(item);
        }
        AccessibilityNodeInfo unnamed = node(null, true);
        unnamed.setCheckable(true);
        Shadows.shadowOf(root).addChild(unnamed);
        ObservationSession.Result frame = session.observe(7, root, 10, 3, 200);
        assertTrue(frame.nodeIds.isEmpty());
        assertEquals("app=demo.settings truncated=false\ntext \"同步\" checked=false"
                + "\ntext \"同步\" checked=true\ntext \"\" checked=false", frame.modelText);
    }

    @Test public void foreignAndUnknownSubtreesNeverSupplyLabelsOrTargets() {
        for (String pkg : new String[]{"other.package", null}) {
            AccessibilityNodeInfo root = node("设置", false);
            AccessibilityNodeInfo row = node(null, true);
            AccessibilityNodeInfo foreign = node(null, false);
            foreign.setPackageName(pkg);
            foreign.setContentDescription("private");
            foreign.setCheckable(true);
            Shadows.shadowOf(foreign).addChild(node("embedded", true));
            Shadows.shadowOf(row).addChild(foreign);
            Shadows.shadowOf(root).addChild(row);
            Shadows.shadowOf(root).addChild(node("网络", true));
            ObservationSession.Result frame = session.observe(7, root, 10, 1, 100);
            assertEquals("app=demo.settings truncated=false\ntext \"设置\"\n[1] click \"网络\"", frame.modelText);
            assertEquals(Collections.singleton("1"), frame.targets.keySet());
            assertEquals("网络", frame.targets.get("1").label);
            assertTrue(frame.targets.get("1").children.isEmpty());
            assertEquals("网络", resolve(AgentAction.click(frame.observationId, "1"), root).node.getText().toString());
        }
    }

    @Test public void childStateStaysWithTheRowAndPasswordStateIsOmitted() {
        AccessibilityNodeInfo row = node("网络", true);
        AccessibilityNodeInfo child = node(null, false);
        child.setCheckable(true);
        child.setChecked(true);
        Shadows.shadowOf(row).addChild(child);
        AccessibilityNodeInfo secret = node("secret", false);
        secret.setPassword(true);
        secret.setCheckable(true);
        Shadows.shadowOf(row).addChild(secret);
        ObservationSession.Result frame = session.observe(7, row, 10, 1, 100);
        assertEquals("app=demo.settings truncated=false\n[1] click \"网络\"\n  text \"\" checked=true", frame.modelText);
    }

    @Test public void selectionIsIndependentOfCheckedAndInvalidatesThePublishedFrame() {
        AccessibilityNodeInfo row = node("蓝牙", true);
        row.setSelected(true);
        ObservationSession.Result frame = session.observe(7, row, 10, 1, 100);
        assertEquals("app=demo.settings truncated=false\n[1] click \"蓝牙\" selected=true", frame.modelText);
        row.setSelected(false);
        assertNull(session.resolveCurrent(frame.observationId, "1", row, 7));
        row.setSelected(true);
        row.setCheckable(true);
        row.setChecked(false);
        row.setEnabled(false);
        ObservationSession.Result disabled = session.observe(7, row, 10, 1, 120);
        assertTrue(disabled.nodeIds.isEmpty());
        assertTrue(disabled.targets.isEmpty());
        assertEquals("app=demo.settings truncated=false\ntext \"蓝牙\" checked=false selected=true enabled=false",
                disabled.modelText);
    }

    @Test public void excludedTextStillParticipatesInLocalRecheck() {
        AccessibilityNodeInfo old = node("网络", true);
        AccessibilityNodeInfo current = node("网络", true);
        AccessibilityNodeInfo before = node("before", false);
        AccessibilityNodeInfo after = node("after", false);
        before.setPackageName("other.package");
        after.setPackageName("other.package");
        Shadows.shadowOf(old).addChild(before);
        Shadows.shadowOf(current).addChild(after);
        ObservationSession.Result frame = session.observe(7, old, 10, 1, 100);
        assertEquals("app=demo.settings truncated=false\n[1] click \"网络\"", frame.modelText);
        assertEquals(AgentActionResult.Code.NODE_NOT_FOUND,
                resolve(AgentAction.click(frame.observationId, "1"), current).failure.code);
        assertEquals(0, refreshes);
    }

    @Test public void changedChildIsRejectedBeforeRefresh() {
        AgentAction click = observe("网络");
        assertEquals(AgentActionResult.Code.NODE_NOT_FOUND, resolve(click, screen("热点")).failure.code);
        assertEquals(0, refreshes);
    }

    @Test public void staleRequestDoesNotConsumeReusedNumber() {
        AgentAction old = observe("网络");
        AgentAction fresh = observe("热点");
        AccessibilityNodeInfo current = screen("热点");
        assertEquals(AgentActionResult.Code.NODE_NOT_FOUND, resolve(old, current).failure.code);
        assertNull(resolve(fresh, current).failure);
        assertEquals(1, refreshes);
    }

    @Test public void passwordAndTruncatedTargetsCannotReachAction() {
        AccessibilityNodeInfo secret = node("secret", true);
        secret.setPassword(true);
        secret.setContentDescription("private");
        ObservationSession.Result hidden = session.observe(7, secret, 10, 2, 100);
        assertEquals("app=demo.settings truncated=false", hidden.modelText);
        assertTrue(hidden.nodeIds.isEmpty());
        assertEquals(AgentActionResult.Code.NODE_NOT_FOUND,
                resolve(AgentAction.click(hidden.observationId, "1"), secret).failure.code);
        AccessibilityNodeInfo current = screen("网络");
        ObservationSession.Result cut = session.observe(7, current, 10, 2, 56);
        assertEquals("app=demo.settings truncated=true\ntext \"设置\"", cut.modelText);
        assertEquals(AgentActionResult.Code.NODE_NOT_FOUND,
                resolve(AgentAction.click(cut.observationId, "1"), current).failure.code);
        assertEquals(0, refreshes);
    }
}
