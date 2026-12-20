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

    static final class Target {
        final int index;
        final List<Source> sources;

        Target(int index, List<Source> sources) {
            this.index = index;
            this.sources = Collections.unmodifiableList(sources);
        }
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
        final StringBuilder states = new StringBuilder();
        boolean action, merged;
        String label, rendered;

        Row(int index, boolean action) {
            this.index = index;
            this.action = action;
        }
    }

    private static List<Row> rows(RawTree tree) {
        String app = tree.entries.get(0).node.app;
        Row[] owners = new Row[tree.entries.size()];
        boolean[] excluded = new boolean[owners.length];
        Map<Integer, Row> rows = new LinkedHashMap<>();
        for (int i = 0; i < owners.length; i++) {
            RawTree.Entry entry = tree.entries.get(i);
            RawTree.Node n = entry.node;
            // Do not resume exporting below a foreign or unidentified package boundary.
            if (!app.equals(n.app) || (entry.parent >= 0 && excluded[entry.parent])) {
                excluded[i] = true;
                continue;
            }
            boolean boundary = n.clickable || n.editable || n.password;
            boolean action = n.clickable && n.enabled && n.visible && !n.password
                    && n.right > n.left && n.bottom > n.top;
            Row owner = boundary || entry.parent < 0 ? null : owners[entry.parent];
            if (action) {
                owner = new Row(i, true);
                rows.put(i, owner);
            }
            owners[i] = owner;
            if (!n.visible || n.password) continue;
            Source source = new Source(i, n);
            boolean labeled = !source.fromDesc || !blank(source.value);
            if (!labeled && n.checked == null) continue;
            if (owner == null) {
                owner = new Row(i, false);
                rows.put(i, owner);
            }
            if (labeled) owner.sources.add(source);
            if (n.checked != null) {
                owner.states.append(owner.index == i ? " checked=" : " childChecked=").append(n.checked);
            }
        }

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
                if (parent != null && !parent.action && !parent.sources.isEmpty()) {
                    row.sources.add(0, parent.sources.get(0));
                    row.label = parent.label + " / " + row.label;
                    parent.merged = parent.states.length() == 0;
                }
            }
            qualified.merge(row.label, 1, Integer::sum);
        }
        List<Row> result = new ArrayList<>();
        for (Row row : rows.values()) {
            if (row.merged || (row.sources.isEmpty() && row.states.length() == 0)) continue;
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
            String prefix = row.action ? "[" + (++count) + "] click " : "text ";
            row.rendered = "\n" + prefix + quote(row.label) + row.states;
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
                targets.put(Integer.toString(targets.size() + 1), new Target(row.index, row.sources));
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
