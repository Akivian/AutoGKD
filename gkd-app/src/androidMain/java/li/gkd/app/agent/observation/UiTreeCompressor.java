package li.gkd.app.agent.observation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;

final class UiTreeCompressor {
    private static boolean blank(String value) {
        if (value == null) return true;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c > ' ' && !Character.isWhitespace(c) && !Character.isSpaceChar(c)) return false;
        }
        return true;
    }

    static final class Source {
        final int index;
        final boolean fromDesc;
        final String value;

        Source(int index, RawTree.Node node) {
            this.index = index;
            fromDesc = blank(node.text);
            value = fromDesc ? node.desc : node.text;
        }
    }

    /** Depth is relative to the owning row. A null label denotes a structural group. */
    static final class Detail {
        final int depth;
        final String label;
        final Boolean checked;
        final boolean selected, enabled;

        Detail(int depth, String label, RawTree.Node node) {
            this.depth = depth;
            this.label = label;
            checked = label == null ? null : node.checked;
            selected = label != null && node.selected;
            enabled = label == null || node.enabled;
        }

        void appendState(StringBuilder out) {
            if (checked != null) out.append(" checked=").append(checked);
            if (selected) out.append(" selected=true");
            if (!enabled) out.append(" enabled=false");
        }
    }

    static final class Target {
        final int index;
        final List<Source> sources;
        final Detail self;
        final List<Detail> children;

        Target(Row row) {
            index = row.index;
            sources = Collections.unmodifiableList(row.sources);
            self = row.self;
            children = Collections.unmodifiableList(row.children);
            actions = row.actions;
        }

        /** Device-reported node actions in display order: click, input, long_press. */
        final String actions;
    }

    static final class Projection {
        final String text;
        final boolean truncated;
        final Map<String, Target> targets;

        Projection(String text, boolean truncated, Map<String, Target> targets) {
            this.text = text;
            this.truncated = truncated;
            this.targets = Collections.unmodifiableMap(targets);
        }
    }

    private static final class Row {
        final int index;
        final List<Source> sources = new ArrayList<>();
        final List<Detail> children = new ArrayList<>();
        Detail self;
        boolean action, merged;
        String label, rendered, actions = "";

        Row(int index, boolean action) {
            this.index = index;
            this.action = action;
        }

        String render(String prefix) {
            StringBuilder out = new StringBuilder("\n").append(prefix).append(quote(label));
            self.appendState(out);
            for (Detail child : children) {
                out.append('\n');
                for (int i = 0; i < child.depth; i++) out.append("  ");
                if (child.label == null) out.append("group");
                else out.append("text ").append(quote(child.label));
                child.appendState(out);
            }
            return out.toString();
        }
    }

    // Work inside each control boundary. A nested control starts its own row, even when disabled.
    private static final class Part {
        final Row owner;
        final String label;
        final boolean state;
        int branches, depth;
        boolean childState, nestedGroup, belowFork, groupedLabels;

        Part(Row owner, String label, boolean state) {
            this.owner = owner;
            this.label = label;
            this.state = state;
        }
    }

    private static void collectDetails(RawTree tree, Part[] parts) {
        // Reverse preorder counts only children that contribute information to the same row.
        for (int i = parts.length - 1; i > 0; i--) {
            Part part = parts[i];
            if (part == null || part.owner.index == i) continue;
            if (part.label == null && !part.state && part.branches == 0) continue;
            Part parent = parts[tree.entries.get(i).parent];
            parent.branches++;
            parent.childState |= part.state || part.childState;
            parent.nestedGroup |= part.nestedGroup || part.branches > 1;
        }
        for (int i = 1; i < parts.length; i++) {
            Part part = parts[i];
            if (part == null || part.owner.index == i) continue;
            Part root = parts[part.owner.index];
            if (!root.childState) continue;
            Part parent = parts[tree.entries.get(i).parent];
            part.depth = parent.depth;
            // The row itself already represents a common wrapper around all its descendants.
            part.belowFork = parent.belowFork || parent.branches > 1;
            boolean group = part.branches > 1 && (part.belowFork || parent.depth > 0);
            // Flat labels already appear in the row. Repeat them only to preserve grouping.
            part.groupedLabels = parent.groupedLabels || (parent.branches > 1 && parent.nestedGroup);
            boolean showLabel = part.label != null && (part.depth > 0 || part.childState || part.groupedLabels);
            if (!group && !showLabel && !part.state) continue;
            String label = part.label == null && part.state ? "" : part.label;
            part.owner.children.add(new Detail(++part.depth, label, tree.entries.get(i).node));
        }
    }

    private static boolean isControlBoundary(RawTree.Node node) {
        return node.clickable || node.editable || node.longClickable || node.password;
    }

    /** Capabilities come from the device node, never from its label. */
    private static String actionsOf(RawTree.Node node) {
        StringJoiner actions = new StringJoiner(",");
        if (node.clickable) actions.add("click");
        if (node.editable) actions.add("input");
        if (node.longClickable) actions.add("long_press");
        return actions.toString();
    }

    private static List<Row> rows(RawTree tree) {
        String app = tree.entries.get(0).node.app;
        Part[] parts = new Part[tree.entries.size()];
        Row[] owners = new Row[parts.length];
        boolean[] excluded = new boolean[parts.length];
        Map<Integer, Row> rows = new LinkedHashMap<>();
        for (int i = 0; i < parts.length; i++) {
            RawTree.Entry entry = tree.entries.get(i);
            RawTree.Node n = entry.node;
            // Do not resume exporting below a foreign or unidentified package boundary.
            if (!app.equals(n.app) || (entry.parent >= 0 && excluded[entry.parent])) {
                excluded[i] = true;
                continue;
            }
            boolean capable = n.clickable || n.editable || n.longClickable;
            boolean action = capable && n.enabled && n.visible && !n.password
                    && n.right > n.left && n.bottom > n.top;
            Row owner = isControlBoundary(n) || entry.parent < 0 ? null : owners[entry.parent];
            if (action || (capable && !n.enabled && n.visible && !n.password)) {
                owner = new Row(i, action);
                owner.actions = actionsOf(n);
                rows.put(i, owner);
            }
            owners[i] = owner;
            boolean visible = n.visible && !n.password;
            Source source = new Source(i, n);
            boolean labeled = visible && (!source.fromDesc || !blank(source.value));
            boolean state = visible && (n.checked != null || n.selected || !n.enabled);
            if (owner == null && !labeled && !state) continue;
            Row row = owner == null ? new Row(i, false) : owner;
            if (owner == null) rows.put(i, row);
            if (labeled) row.sources.add(source);
            parts[i] = new Part(row, labeled ? source.value : null, state);
        }
        collectDetails(tree, parts);

        Map<String, Integer> original = new HashMap<>();
        for (Row row : rows.values()) {
            StringJoiner label = new StringJoiner(" / ");
            for (Source source : row.sources) label.add(source.value);
            row.label = label.toString();
            if (row.action && !row.sources.isEmpty()) original.merge(row.label, 1, Integer::sum);
        }
        Map<String, Integer> qualified = new HashMap<>();
        for (Row row : rows.values()) {
            if (!row.action || row.sources.isEmpty()) continue;
            if (original.get(row.label) > 1) {
                Row parent = rows.get(tree.entries.get(row.index).parent);
                // Only plain containers can qualify a target, even when a control is disabled.
                if (parent != null && !isControlBoundary(tree.entries.get(parent.index).node)
                        && !parent.sources.isEmpty()) {
                    row.sources.add(0, parent.sources.get(0));
                    row.label = parent.label + " / " + row.label;
                    parent.merged = !parts[parent.index].state && parent.children.isEmpty();
                }
            }
            qualified.merge(row.label, 1, Integer::sum);
        }
        List<Row> result = new ArrayList<>();
        for (Row row : rows.values()) {
            if (row.merged || (row.sources.isEmpty() && !parts[row.index].state && row.children.isEmpty())) continue;
            row.self = new Detail(0, row.label, tree.entries.get(row.index).node);
            if (row.action && (row.sources.isEmpty() || qualified.get(row.label) > 1)) row.action = false;
            result.add(row);
        }
        return result;
    }

    static Projection compress(RawTree tree, int maxTargets, int maxChars) {
        List<Row> rows = rows(tree);
        String header = "app=" + tree.entries.get(0).node.app + " truncated=";
        long length = header.length() + 5L;
        int count = 0;
        for (Row row : rows) {
            String prefix = row.action ? "[" + (++count) + "] " + row.actions + " " : "text ";
            row.rendered = row.render(prefix);
            length += row.rendered.length();
        }
        boolean truncated = length > maxChars || count > maxTargets;
        if (truncated && rows.isEmpty()) return null;
        StringBuilder text = new StringBuilder(header).append(truncated);
        if (text.length() > maxChars) return null;
        Map<String, Target> targets = new LinkedHashMap<>();
        // The shorter true header must never make a complete result look truncated.
        int end = rows.size() - (truncated ? 1 : 0);
        for (int i = 0; i < end; i++) {
            Row row = rows.get(i);
            if (row.rendered.length() > maxChars - text.length()) break;
            if (row.action) {
                if (targets.size() == maxTargets) break;
                targets.put(Integer.toString(targets.size() + 1), new Target(row));
            }
            text.append(row.rendered);
        }
        return new Projection(text.toString(), truncated, targets);
    }

    private static String quote(String value) {
        StringBuilder out = new StringBuilder("\"");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"': out.append("\\\""); break;
                case '\\': out.append("\\\\"); break;
                case '\n': out.append("\\n"); break;
                case '\r': out.append("\\r"); break;
                case '\t': out.append("\\t"); break;
                case '\b': out.append("\\b"); break;
                case '\f': out.append("\\f"); break;
                default:
                    if (c < 32) out.append("\\u00").append(Character.forDigit(c >> 4, 16))
                            .append(Character.forDigit(c & 15, 16));
                    else out.append(c);
            }
        }
        return out.append('"').toString();
    }
}
