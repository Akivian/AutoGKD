package li.gkd.app.agent.observation;

import java.util.Collections;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** One session per serial task. Targets advertise the click, input and long-press actions the node reports. */
public final class ObservationSession<N> {
    public enum Failure { NO_SERVICE, NO_ROOT, INCOMPLETE_TREE, INVALID_LIMITS, PAGE_CHANGED }

    /** Preorder detail in the displayed tree. Direct children have depth 1.
     * A null label denotes a group (ignore its flags), an empty one an unlabeled state. */
    public static final class ChildInfo {
        public final int depth;
        public final String label;
        public final Boolean checked;
        public final boolean selected, enabled;

        private ChildInfo(UiTreeCompressor.Detail detail) {
            depth = detail.depth;
            label = detail.label;
            checked = detail.checked;
            selected = detail.selected;
            enabled = detail.enabled;
        }
    }

    /** Final unescaped label and the target's own flags. Null checked is unknown, not off. */
    public static final class TargetInfo {
        public final String label;
        public final Boolean checked;
        public final boolean selected, enabled;
        public final List<ChildInfo> children;
        /** Comma-separated device actions, for example "click,input". */
        public final String actions;

        private TargetInfo(UiTreeCompressor.Target target) {
            label = target.self.label;
            checked = target.self.checked;
            selected = target.self.selected;
            enabled = target.self.enabled;
            actions = target.actions;
            List<ChildInfo> details = new ArrayList<>(target.children.size());
            for (UiTreeCompressor.Detail child : target.children) details.add(new ChildInfo(child));
            children = Collections.unmodifiableList(details);
        }
    }

    public static final class Result {
        public final Failure failure;
        public final String observationId, packageName, modelText;
        public final Set<String> nodeIds;
        /** Only numbered targets displayed in this observation. No live nodes or resolver data. */
        public final Map<String, TargetInfo> targets;
        /** Root bounds in screen pixels. The host must determine the usable swipe area. */
        public final int left, top, right, bottom;
        public final int targetCount;
        public final boolean truncated;

        Result(Failure failure) {
            this.failure = failure;
            observationId = packageName = modelText = null;
            nodeIds = Collections.emptySet();
            targets = Collections.emptyMap();
            left = top = right = bottom = 0;
            targetCount = 0;
            truncated = false;
        }

        private Result(Frame frame) {
            failure = null;
            observationId = frame.id;
            modelText = frame.projection.text;
            RawTree.Node root = frame.tree.entries.get(0).node;
            packageName = root.app;
            left = root.left;
            top = root.top;
            right = root.right;
            bottom = root.bottom;
            Map<String, TargetInfo> visible = new LinkedHashMap<>();
            frame.projection.targets.forEach((id, target) -> visible.put(id, new TargetInfo(target)));
            targets = Collections.unmodifiableMap(visible);
            nodeIds = targets.keySet();
            targetCount = nodeIds.size();
            truncated = frame.projection.truncated;
        }
    }

    private static final class Frame {
        final String id = UUID.randomUUID().toString();
        final long connection;
        final RawTree tree;
        final UiTreeCompressor.Projection projection;

        Frame(long connection, RawTree tree, UiTreeCompressor.Projection projection) {
            this.connection = connection;
            this.tree = tree;
            this.projection = projection;
        }
    }

    private final RawTree.Reader<N> reader;
    private Frame current;

    ObservationSession(RawTree.Reader<N> reader) {
        this.reader = reader;
    }

    private void clear() {
        current = null;
    }

    Result observe(long connection, N root, int maxNodes, int maxTargets, int maxChars) {
        clear();
        if (maxNodes <= 0 || maxTargets < 0 || maxChars < 0) return new Result(Failure.INVALID_LIMITS);
        if (root == null) return new Result(Failure.NO_ROOT);
        RawTree tree = RawTree.capture(root, reader, maxNodes);
        if (tree == null) return new Result(Failure.INCOMPLETE_TREE);
        String app = tree.entries.get(0).node.app;
        if (app == null || app.isEmpty() || app.contains("\n") || app.contains("\r")) {
            return new Result(Failure.INCOMPLETE_TREE);
        }
        UiTreeCompressor.Projection projection = UiTreeCompressor.compress(tree, maxTargets, maxChars);
        if (projection == null) return new Result(Failure.INVALID_LIMITS);
        current = new Frame(connection, tree, projection);
        return new Result(current);
    }

    private Frame take(String id) {
        Frame frame = current;
        if (frame == null || !frame.id.equals(id)) return null;
        clear();
        return frame;
    }

    void invalidate(String expected) {
        take(expected);
    }

    N resolveCurrent(String id, String nodeId, N root, long connection) {
        Frame frame = take(id);
        if (frame == null || frame.connection != connection) return null;
        UiTreeCompressor.Target target = frame.projection.targets.get(nodeId);
        return target == null ? null : frame.tree.resolve(root, reader, target.index);
    }
}
