package li.gkd.app.agent.observation;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;

/** One session per serial task. Only CLICK targets are advertised. */
public final class ObservationSession<N> {
    public enum Failure { NO_SERVICE, NO_ROOT, INCOMPLETE_TREE, INVALID_LIMITS, PAGE_CHANGED }

    public static final class Result {
        public final Failure failure;
        public final String observationId, packageName, modelText;
        public final Set<String> nodeIds;
        /** Root bounds in screen pixels. The host must determine the usable swipe area. */
        public final int left, top, right, bottom;
        public final int targetCount;
        public final boolean truncated;

        Result(Failure failure) {
            this.failure = failure;
            observationId = packageName = modelText = null;
            nodeIds = Collections.emptySet();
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
            nodeIds = Collections.unmodifiableSet(new LinkedHashSet<>(frame.projection.targets.keySet()));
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
