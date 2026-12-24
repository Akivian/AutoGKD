package li.gkd.app.agent.observation;

import static org.junit.Assert.*;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.CancellationException;
import org.junit.Test;

public class ObservationSessionTest {
    private static final String FULL = "app=demo.settings truncated=false";
    private static final String CUT = "app=demo.settings truncated=true";

    private static class View {
        final String text;
        final View[] children;
        boolean click, password, disabled, selected, hidden, edit, longClick;
        Boolean checked;
        String desc;
        int window = 4;

        View(String text, View... children) {
            this.text = text;
            this.children = children;
        }
    }

    private static View click(String text, View... children) {
        View view = new View(text, children);
        view.click = true;
        return view;
    }

    private static View settings(String label) {
        return new View("", new View("设置"), click("", new View(label)), click("蓝牙"));
    }

    private static View groups(String second) {
        return new View("", new View("工作", click("连接")), new View("个人", click(second)));
    }

    private static class Reader implements RawTree.Reader<View> {
        int reads, children;
        RuntimeException failure;

        public RawTree.Node snapshot(View v) {
            reads++;
            return new RawTree.Node("demo.settings", v.window, v.children.length, "View", null,
                    v.text, v.desc, 0, 0, 40, 40, !v.hidden, !v.disabled, v.click, v.edit, v.password,
                    v.checked, v.selected, v.longClick);
        }

        public View child(View v, int index) {
            children++;
            if (failure != null) throw failure;
            return v.children[index];
        }
    }

    private final Reader reader = new Reader();
    private final ObservationSession<View> session = new ObservationSession<>(reader);

    private ObservationSession.Result observe(View root, int targets, int chars) {
        return session.observe(7, root, 100, targets, chars);
    }

    private String publish(View root) {
        ObservationSession.Result result = observe(root, 50, 1000);
        assertNull(result.failure);
        return result.observationId;
    }

    private View resolve(String id, View root) {
        return session.resolveCurrent(id, "1", root, 7);
    }

    private UiTreeCompressor.Projection project(View root, int targets) {
        return UiTreeCompressor.compress(RawTree.capture(root, reader, 100), targets, 1000);
    }

    @Test public void disabledChildDoesNotDisableParentOrSurvivePartialBudget() {
        View toggle = new View("");
        toggle.checked = true;
        toggle.disabled = true;
        View row = click("", new View("蓝牙"), new View("", toggle));
        String expected = FULL + "\n[1] click \"蓝牙\"\n  text \"\" checked=true enabled=false";
        ObservationSession.Result complete = observe(row, 1, expected.length());
        assertEquals(expected, complete.modelText);
        UiTreeCompressor.Target target = project(row, 1).targets.get("1");
        assertEquals("蓝牙", target.self.label);
        assertNull(target.self.checked);
        assertTrue(target.self.enabled);
        assertEquals(1, target.children.size());
        assertEquals(Boolean.TRUE, target.children.get(0).checked);
        assertFalse(target.children.get(0).enabled);
        assertThrows(UnsupportedOperationException.class, target.children::clear);
        assertSame(row, resolve(complete.observationId, row));
        ObservationSession.Result cut = observe(row, 1, expected.length() - 1);
        assertEquals(CUT, cut.modelText);
        assertTrue(cut.nodeIds.isEmpty());
        assertNull(resolve(cut.observationId, row));
        String id = publish(row);
        toggle.disabled = false;
        assertNull(resolve(id, row));
    }

    @Test public void samePreorderDifferentGroupsAndRedundantWrappers() {
        View sound = new View("声音"), vibration = new View("振动");
        View on = new View(""), off = new View("");
        on.checked = true;
        off.checked = false;
        View pair = click("", new View("", sound, on), new View("", vibration, off));
        String expected = FULL + "\n[1] click \"声音 / 振动\""
                + "\n  group\n    text \"声音\"\n    text \"\" checked=true"
                + "\n  group\n    text \"振动\"\n    text \"\" checked=false";
        assertEquals(expected, project(pair, 1).text);
        View wrapped = click("", new View("", new View("", sound, on), new View("", vibration, off)));
        assertEquals(expected, project(wrapped, 1).text);
        pair.children[0] = new View("", new View("", pair.children[0]), new View(""));
        assertEquals(expected, project(pair, 1).text);
        View split = click("", new View("", sound, vibration), new View("", on, off));
        assertEquals(FULL + "\n[1] click \"声音 / 振动\""
                + "\n  group\n    text \"声音\"\n    text \"振动\""
                + "\n  group\n    text \"\" checked=true\n    text \"\" checked=false", project(split, 1).text);
    }

    @Test public void flatDescriptionIsNotRepeatedUnderTheSwitchRow() {
        View toggle = new View("");
        toggle.checked = false;
        View row = click("", new View("蓝牙"), new View("允许附近的设备连接"), toggle);
        String expected = FULL + "\n[1] click \"蓝牙 / 允许附近的设备连接\"\n  text \"\" checked=false";
        assertEquals(expected, observe(row, 1, expected.length()).modelText);
    }

    @Test public void hiddenGroupCannotExportItsOwnStateOrLabel() {
        View toggle = new View("");
        toggle.checked = false;
        View group = new View("hidden", new View("声音"), toggle);
        group.hidden = group.selected = group.disabled = true;
        group.checked = true;
        View row = click("", group, new View("", new View("振动")));
        assertEquals(FULL + "\n[1] click \"声音 / 振动\"\n  group\n    text \"声音\""
                + "\n    text \"\" checked=false\n  text \"振动\"", project(row, 1).text);
    }

    @Test public void nestedControlsRetainTheirOwnStatesAndQualifiedLabels() {
        View disabled = click("", new View("设备"));
        disabled.disabled = true;
        View inner = click("详情");
        inner.selected = true;
        View outer = click("蓝牙", disabled, inner);
        UiTreeCompressor.Projection p = project(outer, 2);
        assertEquals(FULL + "\n[1] click \"蓝牙\"\ntext \"设备\" enabled=false"
                + "\n[2] click \"详情\" selected=true", p.text);
        assertTrue(p.targets.get("1").children.isEmpty());
        assertTrue(p.targets.get("2").self.selected);
        UiTreeCompressor.Projection limited = project(groups("连接"), 1);
        assertEquals(Collections.singleton("1"), limited.targets.keySet());
        assertEquals("工作 / 连接", limited.targets.get("1").self.label);
    }

    @Test public void targetsAreImmutableSnapshotsOfTheFinalBudgetedRows() {
        View toggle = new View("");
        toggle.checked = false;
        toggle.disabled = true;
        View row = click("蓝牙\n\"A\"", toggle);
        row.selected = true;
        View root = new View("", row, click("未展示"));
        ObservationSession.Result frame = observe(root, 1, 500);
        assertEquals(Collections.singleton("1"), frame.targets.keySet());
        assertEquals(frame.nodeIds, frame.targets.keySet());
        ObservationSession.TargetInfo target = frame.targets.get("1");
        assertEquals(row.text, target.label);
        assertNull(target.checked);
        assertTrue(target.selected && target.enabled);
        assertThrows(UnsupportedOperationException.class, frame.targets::clear);
        assertThrows(UnsupportedOperationException.class, target.children::clear);
        toggle.checked = true;
        assertEquals(Boolean.TRUE, observe(root, 1, 500).targets.get("1").children.get(0).checked);
        ObservationSession.ChildInfo child = target.children.get(0);
        assertEquals(1, child.depth);
        assertEquals("", child.label);
        assertFalse(child.enabled);
        assertEquals(Boolean.FALSE, child.checked);
        assertTrue(observe(root, 1, 50).targets.isEmpty());
        assertTrue(observe(null, 1, 500).targets.isEmpty());
        assertEquals("工作 / 连接", observe(groups("连接"), 1, 500).targets.get("1").label);
    }

    @Test public void groupedChildrenUseRelativeDepthAndExcludeProtectedContent() {
        View on = new View(""), off = new View(""), secret = new View("secret");
        on.checked = true;
        off.checked = false;
        secret.password = secret.selected = true;
        View row = click("", new View("", new View("声音"), on), secret, new View("", new View("振动"), off));
        ObservationSession.TargetInfo info = observe(row, 1, 500).targets.get("1");
        assertEquals("声音 / 振动", info.label);
        assertEquals(6, info.children.size());
        assertNull(info.children.get(0).label);
        assertEquals(1, info.children.get(3).depth);
        assertEquals(2, info.children.get(4).depth);
        assertEquals("振动", info.children.get(4).label);
        assertEquals(Boolean.FALSE, info.children.get(5).checked);
    }

    @Test public void networkUsesCurrentParentOnlyOnce() {
        View old = settings("网络"), fresh = settings("网络");
        ObservationSession.Result r = observe(old, 2, 73);
        assertEquals(FULL + "\ntext \"设置\"\n[1] click \"网络\"\n[2] click \"蓝牙\"", r.modelText);
        assertEquals(2, r.targetCount);
        assertSame(fresh.children[1], resolve(r.observationId, fresh));
        assertNull(resolve(r.observationId, fresh));
        assertEquals(10, reader.reads);
        assertEquals(8, reader.children);
        UiTreeCompressor.Target target = project(old, 2).targets.get("1");
        assertEquals(2, target.index);
        assertEquals(3, target.sources.get(0).index);
    }

    @Test public void noOrphanNumberAtNetworkBoundary() {
        View root = settings("网络");
        String prefix = CUT + "\ntext \"设置\"\n[1] click \"网络\"";
        for (int limit : new int[]{72, prefix.length()}) {
            ObservationSession.Result r = observe(root, 2, limit);
            assertEquals(prefix, r.modelText);
            assertEquals("demo.settings", r.packageName);
            assertEquals(Collections.singleton("1"), r.nodeIds);
            assertThrows(UnsupportedOperationException.class, r.nodeIds::clear);
            assertArrayEquals(new int[]{0, 0, 40, 40}, new int[]{r.left, r.top, r.right, r.bottom});
            assertEquals(1, r.targetCount);
            assertSame(root.children[1], resolve(r.observationId, root));
        }
        ObservationSession.Result shorter = observe(root, 2, prefix.length() - 1);
        assertEquals(CUT + "\ntext \"设置\"", shorter.modelText);
        assertTrue(shorter.nodeIds.isEmpty());
        assertNull(resolve(shorter.observationId, root));
        assertEquals(CUT, observe(root, 2, 32).modelText);
        assertEquals(ObservationSession.Failure.INVALID_LIMITS, observe(root, 2, 31).failure);
    }

    @Test public void groupsBeforeBudgetAndHiddenChanges() {
        View root = groups("连接");
        UiTreeCompressor.Projection p = project(root, 2);
        assertEquals(FULL + "\n[1] click \"工作 / 连接\"\n[2] click \"个人 / 连接\"", p.text);
        assertEquals(1, p.targets.get("1").sources.get(0).index);
        assertEquals(2, p.targets.get("1").sources.get(1).index);
        assertEquals(4, p.targets.get("2").index);
        ObservationSession.Result r = observe(root, 1, 1000);
        assertEquals(CUT + "\n[1] click \"工作 / 连接\"", r.modelText);
        assertNull(resolve(r.observationId, groups("其他")));
        View renamed = groups("连接");
        renamed.children[0] = new View("分组", click("连接"));
        assertNull(resolve(publish(root), renamed));
    }

    @Test public void disabledControlsCannotQualifyDuplicateChildButtons() {
        View wifi = click("", click("详情"), new View("无线网络"));
        View gps = click("定位", click("详情"));
        wifi.disabled = gps.disabled = true;
        View root = new View("", wifi, gps);
        ObservationSession.Result frame = observe(root, 2, 500);
        assertEquals(FULL + "\ntext \"无线网络\" enabled=false\ntext \"详情\""
                + "\ntext \"定位\" enabled=false\ntext \"详情\"", frame.modelText);
        assertTrue(frame.nodeIds.isEmpty());
        assertTrue(frame.targets.isEmpty());
        assertNull(resolve(frame.observationId, root));
    }

    @Test public void ambiguousAndQualifiedCollisions() {
        UiTreeCompressor.Projection p = project(new View("", click("连接"), click("连接")), 1);
        assertEquals(FULL + "\ntext \"连接\"\ntext \"连接\"", p.text);
        assertTrue(p.targets.isEmpty());
        View g = groups("连接");
        p = project(new View("", g.children[0], g.children[1], click("工作 / 连接")), 5);
        assertEquals(FULL + "\ntext \"工作 / 连接\"\n[1] click \"个人 / 连接\"\ntext \"工作 / 连接\"", p.text);
        assertEquals(4, p.targets.get("1").index);
    }

    @Test public void nestedBoundariesSurviveDemotion() {
        View outer = click("", new View("蓝牙"), click("", new View("详情")));
        UiTreeCompressor.Projection p = project(new View("", outer), 5);
        assertEquals(FULL + "\n[1] click \"蓝牙\"\n[2] click \"详情\"", p.text);
        assertEquals(2, p.targets.get("1").sources.get(0).index);
        assertEquals(4, p.targets.get("2").sources.get(0).index);
        outer.children[0] = new View("");
        assertEquals(3, project(new View("", outer), 5).targets.get("1").index);
        p = project(new View("", click("", click("详情")), click("", click("详情"))), 5);
        assertEquals(FULL + "\ntext \"详情\"\ntext \"详情\"", p.text);
        assertTrue(p.targets.isEmpty());
        p = project(new View("", click("", new View("蓝牙"), new View("已关闭"), click(""))), 5);
        assertEquals(FULL + "\n[1] click \"蓝牙 / 已关闭\"", p.text);
        assertEquals(2, p.targets.get("1").sources.size());
    }

    @Test public void exactUtf16AndEscapedBudget() {
        assertEquals(FULL, observe(new View(""), 0, 33).modelText);
        assertEquals(ObservationSession.Failure.INVALID_LIMITS, observe(new View(""), 0, 32).failure);
        View emoji = new View("", click("😀\n\"开\""));
        assertEquals(FULL + "\n[1] click \"😀\\n\\\"开\\\"\"", observe(emoji, 1, 55).modelText);
        assertEquals(CUT, observe(emoji, 1, 54).modelText);
        View[] items = new View[10];
        for (int i = 0; i < 10; i++) items[i] = click("A" + (i + 1));
        assertEquals(185, observe(new View("", items), 10, 185).modelText.length());
        ObservationSession.Result r = observe(new View("", items), 10, 184);
        assertEquals(167, r.modelText.length());
        assertEquals(9, r.targetCount);
    }

    @Test public void strictRecheckRejectsChangesAfterTarget() {
        View old = settings("网络");
        assertNull(resolve(publish(old), settings("蓝牙")));
        assertNull(resolve(publish(old), new View("", new View("设置"), click("蓝牙"), old.children[1])));
        assertNull(resolve(publish(old), new View("", old.children[0], old.children[1], click("网络"))));
        assertNull(resolve(publish(old), new View("", old.children[0], old.children[1], old.children[2], click("网络"))));
        View a = click("网络", new View(""), click("详情"));
        assertNull(resolve(publish(a), click("网络", new View("新增"), click("详情"))));
        assertNull(resolve(publish(a), click("网络", new View(""), new View("详情"))));
        assertNull(resolve(publish(a), click("网络", new View(""), click("其他"))));
        View timer = new View("", new View("剩余 10 秒"), click("网络"));
        String id = publish(timer);
        assertNull(resolve(id, new View("", new View("剩余 9 秒"), click("网络"))));
        assertNull(resolve(id, timer));
        id = observe(new View("", click("网络"), new View("10")), 1, 48).observationId;
        assertNull(resolve(id, new View("", click("网络"), new View("9"))));
    }

    @Test public void staleReplyCannotConsumeNewFrame() {
        View root = click("网络");
        String old = publish(root), fresh = publish(root);
        session.invalidate(old);
        assertNull(resolve(old, root));
        assertSame(root, resolve(fresh, root));
        assertNull(session.resolveCurrent(publish(root), "01", root, 7));
        assertNull(session.resolveCurrent(publish(root), "1", root, 8));
        String id = publish(root);
        session.invalidate(id);
        assertNull(resolve(id, root));
    }

    @Test public void incompleteOrFailedObservationDropsPreviousFrame() {
        View root = settings("网络");
        String id = publish(root);
        assertEquals(ObservationSession.Failure.NO_ROOT, observe(null, 1, 100).failure);
        assertNull(resolve(id, root));
        assertEquals(ObservationSession.Failure.INCOMPLETE_TREE, session.observe(7, root, 4, 2, 100).failure);
        root.children[1] = null;
        assertEquals(ObservationSession.Failure.INCOMPLETE_TREE, observe(root, 2, 100).failure);
        root.children[1] = click("网络");
        root.children[1].window++;
        assertEquals(ObservationSession.Failure.INCOMPLETE_TREE, observe(root, 2, 100).failure);
    }

    @Test public void blankLabelsUseDescriptionOrLoseTheirNumber() {
        View button = click("\u3000\u00a0");
        button.desc = "帮助";
        UiTreeCompressor.Projection p = project(new View("", button, click("\u3000")), 2);
        assertEquals(FULL + "\n[1] click \"帮助\"", p.text);
        assertTrue(p.targets.get("1").sources.get(0).fromDesc);
    }

    @Test public void passwordAndDescription() {
        View secret = click("secret");
        secret.password = true;
        secret.desc = "private";
        View button = click("");
        button.desc = "帮助";
        UiTreeCompressor.Projection p = project(new View("", secret, button), 2);
        assertEquals(FULL + "\n[1] click \"帮助\"", p.text);
        assertTrue(p.targets.get("1").sources.get(0).fromDesc);
        assertNull(reader.snapshot(secret).text);
        assertNull(reader.snapshot(secret).desc);
        button.disabled = true;
        assertTrue(project(button, 2).targets.isEmpty());
    }

    @Test public void deepTreeUsesIterativeTraversalAndExactNodeLimit() {
        View target = click("网络");
        View root = target;
        for (int i = 0; i < 10000; i++) root = new View("", root);
        ObservationSession.Result r = session.observe(7, root, 10001, 1, 100);
        assertNull(r.failure);
        assertSame(target, resolve(r.observationId, root));
        assertEquals(20002, reader.reads);
        assertEquals(20000, reader.children);
    }

    @Test public void changesOrMissingChildrenInvalidateEvenAfterFindingTarget() {
        View old = settings("网络");
        View fresh = settings("网络");
        fresh.children[2] = null;
        String id = publish(old);
        assertNull(resolve(id, fresh));
        assertNull(resolve(id, old));
        fresh = settings("网络");
        fresh.children[1].disabled = true;
        assertNull(resolve(publish(old), fresh));
        fresh = settings("网络");
        fresh.children[1].desc = "不同";
        assertNull(resolve(publish(old), fresh));
        fresh = settings("网络");
        fresh.window++;
        assertNull(resolve(publish(old), fresh));
    }

    @Test public void invalidLimitsAndUnknownIdNeverLeaveAnActionableFrame() {
        View root = click("网络");
        String id = publish(root);
        assertEquals(ObservationSession.Failure.INVALID_LIMITS, observe(root, -1, 100).failure);
        assertNull(resolve(id, root));
        assertEquals(ObservationSession.Failure.INVALID_LIMITS, observe(root, 1, -1).failure);
        assertEquals(ObservationSession.Failure.INVALID_LIMITS, session.observe(7, root, 0, 1, 100).failure);
        id = publish(root);
        assertNull(session.resolveCurrent(id, "99", root, 7));
        assertNull(resolve(id, root));
        ObservationSession.Result empty = observe(new View("设置"), 0, 100);
        assertNull(empty.failure);
        assertEquals(0, empty.targetCount);
        assertFalse(empty.truncated);
    }

    @Test public void readFailuresPropagateAndConsume() {
        View root = settings("网络");
        for (RuntimeException error : new RuntimeException[]{new CancellationException(), new IllegalStateException("timeout")}) {
            String id = publish(root);
            reader.failure = error;
            assertSame(error, assertThrows(RuntimeException.class, () -> resolve(id, root)));
            assertNull(resolve(id, root));
            assertSame(error, assertThrows(RuntimeException.class, () -> publish(root)));
            reader.failure = null;
        }
    }

    @Test public void editableAndLongPressNodesAreNumberedWithTheirDeviceActions() {
        View search = new View("搜索框");
        search.edit = true;
        View more = new View("更多");
        more.longClick = true;
        View both = click("发送");
        both.longClick = true;
        View locked = new View("备注");
        locked.edit = true;
        locked.disabled = true;
        View secret = new View("");
        secret.edit = true;
        secret.password = true;
        ObservationSession.Result frame = observe(new View("", search, more, both, locked, secret, click("取消")), 50, 1000);
        assertNull(frame.failure);
        assertEquals(FULL + "\n[1] input \"搜索框\"\n[2] long_press \"更多\"\n[3] click,long_press \"发送\""
                + "\ntext \"备注\" enabled=false\n[4] click \"取消\"", frame.modelText);
        assertEquals(List.of("1", "2", "3", "4"), List.copyOf(frame.nodeIds));
        assertEquals("input", frame.targets.get("1").actions);
        assertEquals("long_press", frame.targets.get("2").actions);
        assertEquals("click,long_press", frame.targets.get("3").actions);
        assertEquals("click", frame.targets.get("4").actions);
        search.edit = false;
        assertNull(session.resolveCurrent(frame.observationId, "1",
                new View("", search, more, both, locked, secret, click("取消")), 7));
    }
}
