package li.gkd.app.agent.observation;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** Preorder indices are local to this tree. Parent and child index encode the original path. */
final class RawTree {
    interface Reader<N> {
        Node snapshot(N node);
        N child(N node, int index);
    }

    static final class Node {
        final String app, type, id, text, desc;
        final int window, children, left, top, right, bottom;
        final boolean visible, enabled, clickable, editable, password, selected, longClickable;
        final Boolean checked;

        Node(String app, int window, int children, String type, String id, String text, String desc,
             int left, int top, int right, int bottom, boolean visible, boolean enabled,
             boolean clickable, boolean editable, boolean password, Boolean checked) {
            this(app, window, children, type, id, text, desc, left, top, right, bottom,
                    visible, enabled, clickable, editable, password, checked, false);
        }

        Node(String app, int window, int children, String type, String id, String text, String desc,
             int left, int top, int right, int bottom, boolean visible, boolean enabled,
             boolean clickable, boolean editable, boolean password, Boolean checked, boolean selected) {
            this(app, window, children, type, id, text, desc, left, top, right, bottom,
                    visible, enabled, clickable, editable, password, checked, selected, false);
        }

        Node(String app, int window, int children, String type, String id, String text, String desc,
             int left, int top, int right, int bottom, boolean visible, boolean enabled,
             boolean clickable, boolean editable, boolean password, Boolean checked, boolean selected,
             boolean longClickable) {
            this.app = app;
            this.window = window;
            this.children = children;
            this.type = type;
            this.id = id;
            this.text = password ? null : text;
            this.desc = password ? null : desc;
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
            this.visible = visible;
            this.enabled = enabled;
            this.clickable = clickable;
            this.editable = editable;
            this.password = password;
            this.checked = checked;
            this.selected = selected;
            this.longClickable = longClickable;
        }

        boolean same(Node n) {
            return window == n.window && children == n.children && Objects.equals(app, n.app)
                    && Objects.equals(type, n.type) && Objects.equals(id, n.id)
                    && Objects.equals(text, n.text) && Objects.equals(desc, n.desc)
                    && left == n.left && top == n.top && right == n.right && bottom == n.bottom
                    && visible == n.visible && enabled == n.enabled && clickable == n.clickable
                    && editable == n.editable && password == n.password && selected == n.selected
                    && longClickable == n.longClickable
                    && Objects.equals(checked, n.checked);
        }
    }

    static final class Entry {
        final Node node;
        final int parent, childIndex;

        Entry(Node node, int parent, int childIndex) {
            this.node = node;
            this.parent = parent;
            this.childIndex = childIndex;
        }
    }

    private static final class Cursor<N> {
        final N live;
        final int index, count;
        int next;

        Cursor(N live, int index, int count) {
            this.live = live;
            this.index = index;
            this.count = count;
        }
    }

    final List<Entry> entries;

    private RawTree(List<Entry> entries) {
        this.entries = Collections.unmodifiableList(entries);
    }

    private interface Visitor<N> {
        boolean visit(int index, int parent, int slot, Node node, N live);
    }

    private static <N> boolean walk(N root, Reader<N> reader, int limit, Visitor<N> visitor) {
        ArrayDeque<Cursor<N>> stack = new ArrayDeque<>();
        N current = root;
        int index = 0;
        while (true) {
            if (current == null || index >= limit) return false;
            Node node = reader.snapshot(current);
            Cursor<N> parent = stack.peek();
            if (!visitor.visit(index, parent == null ? -1 : parent.index,
                    parent == null ? -1 : parent.next - 1, node, current)) return false;
            if (node.children > 0) stack.push(new Cursor<>(current, index, node.children));
            index++;
            while (!stack.isEmpty() && stack.peek().next == stack.peek().count) stack.pop();
            if (stack.isEmpty()) return true;
            if (index >= limit) return false;
            Cursor<N> cursor = stack.peek();
            current = reader.child(cursor.live, cursor.next++);
        }
    }

    static <N> RawTree capture(N root, Reader<N> reader, int limit) {
        List<Entry> entries = new ArrayList<>();
        boolean complete = walk(root, reader, limit, (i, parent, slot, node, live) -> {
            if (i > 0 && node.window != entries.get(0).node.window) return false;
            entries.add(new Entry(node, parent, slot));
            return true;
        });
        return complete ? new RawTree(entries) : null;
    }

    <N> N resolve(N root, Reader<N> reader, int target) {
        // Keep only the current target until all later siblings have also passed.
        class Check implements Visitor<N> {
            N found;
            public boolean visit(int i, int parent, int slot, Node node, N live) {
                Entry old = entries.get(i);
                if (old.parent != parent || old.childIndex != slot || !old.node.same(node)) return false;
                if (i == target) found = live;
                return true;
            }
        }
        Check check = new Check();
        return walk(root, reader, entries.size(), check) ? check.found : null;
    }
}
