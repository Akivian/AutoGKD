package li.gkd.app.agent;

import android.app.Application;
import android.content.ComponentName;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAccessibilityNodeInfo;
import org.robolectric.shadows.ShadowPackageManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

@SuppressWarnings("deprecation")
@RunWith(RobolectricTestRunner.class)
@Config(sdk = {26, 33}, application = Application.class, manifest = Config.NONE)
public class AndroidAgentActionsTest {
    private static final String PACKAGE = "org.example.agentfixture";

    private static AccessibilityNodeInfo node(String packageName) {
        AccessibilityNodeInfo node = AccessibilityNodeInfo.obtain();
        node.setPackageName(packageName);
        node.setClassName("android.widget.EditText");
        node.setText("initial");
        node.setBoundsInScreen(new Rect(0, 0, 100, 100));
        node.setVisibleToUser(true);
        node.setEnabled(true);
        node.setEditable(true);
        node.setClickable(true);
        node.setLongClickable(true);
        return node;
    }

    private static AndroidAgentActions actions(AccessibilityNodeInfo mapped) {
        return new AndroidAgentActions(
                (observationId, nodeId, root) ->
                        "obs-1".equals(observationId) && "n1".equals(nodeId) ? mapped : null,
                new AgentAppPackages(Collections.singletonMap("fixture", PACKAGE)));
    }

    private static AndroidAgentActions.NodeResolution resolve(
            AndroidAgentActions actions, AgentAction action, AccessibilityNodeInfo root) {
        return actions.resolveNode(action, root, AccessibilityNodeInfo::refresh);
    }

    @Test
    public void onlyCurrentMappedNodeIsAcceptedAndRefreshedAsCopy() {
        AccessibilityNodeInfo original = node(PACKAGE);
        AccessibilityNodeInfo root = node(PACKAGE);
        AndroidAgentActions actions = actions(original);

        AndroidAgentActions.NodeResolution accepted =
                resolve(actions, AgentAction.click("obs-1", "n1"), root);
        assertNull(accepted.failure);
        assertNotNull(accepted.node);
        assertNotSame(original, accepted.node);
        assertEquals("initial", accepted.node.getText().toString());

        assertEquals(AgentActionResult.Code.NODE_NOT_FOUND,
                resolve(actions, AgentAction.click("old-obs", "n1"), root).failure.code);
        assertEquals(AgentActionResult.Code.NODE_NOT_FOUND,
                resolve(actions, AgentAction.click("obs-1", "n99"), root).failure.code);

        Shadows.shadowOf(original).setRefreshReturnValue(false);
        assertEquals(AgentActionResult.Code.STALE_NODE,
                resolve(actions, AgentAction.click("obs-1", "n1"), root).failure.code);
    }

    @Test
    public void resolverReceivesActiveRootAndRefreshUsesSeparateCopy() {
        AccessibilityNodeInfo root = node(PACKAGE);
        AccessibilityNodeInfo original = node(PACKAGE);
        AndroidAgentActions actions = new AndroidAgentActions((observationId, nodeId, currentRoot) -> {
            assertSame(root, currentRoot);
            return original;
        }, new AgentAppPackages(Collections.emptyMap()));
        AndroidAgentActions.NodeResolution result = actions.resolveNode(
                AgentAction.click("obs-1", "n1"), root, copy -> {
                    assertNotSame(original, copy);
                    return false;
                });
        assertEquals(AgentActionResult.Code.STALE_NODE, result.failure.code);
    }

    @Test
    public void foreignDisabledHiddenAndNonEditableNodesAreRejected() {
        AccessibilityNodeInfo original = node(PACKAGE);
        AccessibilityNodeInfo root = node(PACKAGE);
        AndroidAgentActions actions = actions(original);
        AgentAction click = AgentAction.click("obs-1", "n1");

        assertEquals(AgentActionResult.Code.STALE_NODE,
                resolve(actions, click, node("org.example.other")).failure.code);
        original.setEnabled(false);
        assertEquals(AgentActionResult.Code.NODE_NOT_ACTIONABLE,
                resolve(actions, click, root).failure.code);
        original.setEnabled(true);
        original.setVisibleToUser(false);
        assertEquals(AgentActionResult.Code.NODE_NOT_ACTIONABLE,
                resolve(actions, click, root).failure.code);
        original.setVisibleToUser(true);
        original.setBoundsInScreen(new Rect());
        assertEquals(AgentActionResult.Code.NODE_NOT_ACTIONABLE,
                resolve(actions, click, root).failure.code);
        original.setBoundsInScreen(new Rect(0, 0, 100, 100));
        original.setEditable(false);
        assertEquals(AgentActionResult.Code.NODE_NOT_ACTIONABLE,
                resolve(actions, AgentAction.input("obs-1", "n1", "text"), root).failure.code);
        original.setClickable(false);
        assertEquals(AgentActionResult.Code.NODE_NOT_ACTIONABLE,
                resolve(actions, click, root).failure.code);
        original.setLongClickable(false);
        assertEquals(AgentActionResult.Code.NODE_NOT_ACTIONABLE,
                resolve(actions, AgentAction.longPress("obs-1", "n1"), root).failure.code);
    }

    /** Harness owns app and action scope. Package or widget class alone must not block a valid click. */
    @Test
    public void clickableSettingsRowsAndTogglesAreNotRefusedByPackageOrClass() {
        AgentAction click = AgentAction.click("obs-1", "n1");
        AccessibilityNodeInfo row = node("com.android.settings");
        row.setClassName("android.widget.LinearLayout");
        assertNull(resolve(actions(row), click, row).failure);
        AccessibilityNodeInfo toggle = node(PACKAGE);
        toggle.setClassName("android.widget.Switch");
        toggle.setCheckable(true);
        assertNull(resolve(actions(toggle), click, toggle).failure);

        toggle.setClickable(false);
        assertEquals(AgentActionResult.Code.NODE_NOT_ACTIONABLE,
                resolve(actions(toggle), click, toggle).failure.code);
        toggle.setClickable(true);
        toggle.setEnabled(false);
        assertEquals(AgentActionResult.Code.NODE_NOT_ACTIONABLE,
                resolve(actions(toggle), click, toggle).failure.code);
        toggle.setEnabled(true);
        assertEquals(AgentActionResult.Code.STALE_NODE,
                actions(toggle).resolveNode(click, toggle, copy -> false).failure.code);
    }

    @Test
    public void capabilityIsRecheckedPerActionAfterRefresh() {
        AccessibilityNodeInfo target = node(PACKAGE);
        AndroidAgentActions actions = actions(target);
        assertEquals(AgentActionResult.Code.NODE_NOT_ACTIONABLE,
                actions.resolveNode(AgentAction.longPress("obs-1", "n1"), target, copy -> {
                    copy.setLongClickable(false);
                    return true;
                }).failure.code);

        target.setClickable(false);
        assertNull(resolve(actions, AgentAction.input("obs-1", "n1", "synthetic"), target).failure);
        assertEquals(AgentActionResult.Code.NODE_NOT_ACTIONABLE,
                resolve(actions, AgentAction.click("obs-1", "n1"), target).failure.code);
    }

    @Test
    public void globalActionsRequireTheExpectedActivePackage() {
        assertNull(AndroidAgentActions.checkForeground(PACKAGE, node(PACKAGE)));
        assertEquals(AgentActionResult.Code.SCREEN_UNAVAILABLE,
                AndroidAgentActions.checkForeground(PACKAGE, null).code);
        assertEquals(AgentActionResult.Code.ACTION_REJECTED,
                AndroidAgentActions.checkForeground(null, node(PACKAGE)).code);
        assertEquals(AgentActionResult.Code.FOREGROUND_CHANGED,
                AndroidAgentActions.checkForeground(PACKAGE, node(PACKAGE + ".other")).code);
    }

    @Test
    public void inputRefusesDisabledPasswordAndStaleFields() {
        AccessibilityNodeInfo target = node(PACKAGE);
        AndroidAgentActions actions = actions(target);
        AgentAction input = AgentAction.input("obs-1", "n1", "synthetic");
        target.setEnabled(false);
        assertEquals(AgentActionResult.Code.NODE_NOT_ACTIONABLE,
                resolve(actions, input, target).failure.code);
        target.setEnabled(true);
        target.setPassword(true);
        assertEquals(AgentActionResult.Code.NODE_NOT_ACTIONABLE,
                resolve(actions, input, target).failure.code);
        target.setPassword(false);
        assertEquals(AgentActionResult.Code.STALE_NODE,
                actions.resolveNode(input, target, copy -> false).failure.code);
        assertEquals(AgentActionResult.Code.NODE_NOT_ACTIONABLE,
                actions.resolveNode(input, target, copy -> {
                    copy.setPassword(true);
                    return true;
                }).failure.code);
    }

    @Test
    public void absoluteSwipeMustStayWithinTheSelectedBounds() {
        AccessibilityNodeInfo root = node(PACKAGE);
        AgentAction up = AgentAction.swipe(80, 90, 80, 20, 450);
        assertTrue(AndroidAgentActions.swipeInsideWindow(up, root));
        root.setBoundsInScreen(new Rect(50, 20, 100, 90));
        assertFalse(AndroidAgentActions.swipeInsideWindow(up, root));
        root.setBoundsInScreen(new Rect(50, 21, 100, 100));
        assertFalse(AndroidAgentActions.swipeInsideWindow(up, root));
        root.setBoundsInScreen(new Rect());
        assertFalse(AndroidAgentActions.swipeInsideWindow(up, root));
    }

    @Test
    public void inputUsesSetTextActionIncludingUnicodeAndEmptyText() {
        AccessibilityNodeInfo target = node(PACKAGE);
        ShadowAccessibilityNodeInfo shadow = Shadows.shadowOf(target);
        List<String> texts = new ArrayList<>();
        shadow.setOnPerformActionListener((action, arguments) -> {
            assertEquals(AccessibilityNodeInfo.ACTION_SET_TEXT, action);
            String text = arguments.getCharSequence(
                    AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE).toString();
            texts.add(text);
            return !text.isEmpty();
        });

        AndroidAgentActions actions = actions(target);
        assertTrue(actions.setText(target, "蓝牙 Bluetooth"));
        assertFalse(actions.setText(target, ""));
        assertEquals(java.util.Arrays.asList("蓝牙 Bluetooth", ""), texts);
    }

    @Test
    public void launchUsesResolvedPackageAndPropagatesUnavailableApp() {
        Application app = RuntimeEnvironment.getApplication();
        ShadowPackageManager packages = Shadows.shadowOf(app.getPackageManager());
        ComponentName activity = new ComponentName(PACKAGE, PACKAGE + ".MainActivity");
        packages.addActivityIfNotPresent(activity);
        IntentFilter filter = new IntentFilter(Intent.ACTION_MAIN);
        filter.addCategory(Intent.CATEGORY_LAUNCHER);
        packages.addIntentFilterForActivity(activity, filter);

        AndroidAgentActions actions = actions(null);
        assertTrue(actions.openApp(app, "fixture").isSuccess());
        Intent launched = Shadows.shadowOf(app).getNextStartedActivity();
        assertNotNull(launched);
        assertEquals(activity, launched.getComponent());
        assertTrue((launched.getFlags() & Intent.FLAG_ACTIVITY_NEW_TASK) != 0);
        assertTrue(actions.openApp(app, PACKAGE).isSuccess());
        assertEquals(activity, Shadows.shadowOf(app).getNextStartedActivity().getComponent());
        packages.addActivityIfNotPresent(new ComponentName("org.example.hidden", "HiddenActivity"));
        assertEquals(AgentActionResult.Code.PACKAGE_NOT_FOUND,
                actions.openApp(app, "org.example.hidden").code);
        assertEquals(AgentActionResult.Code.PACKAGE_NOT_FOUND,
                actions.openApp(app, "fixtur").code);

        assertEquals(AgentActionResult.Code.PACKAGE_NOT_FOUND,
                actions.openApp(app, "org.example.missing").code);
        assertNull(Shadows.shadowOf(app).getNextStartedActivity());
    }
}
