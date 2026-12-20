package li.gkd.app.agent.harness;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/** Read-only input for one decision. Bounds are usable screen pixels, right/bottom exclusive. */
public final class HarnessObservation {
    public final String id;
    public final String packageName;
    public final String tree;
    public final Set<String> nodeIds;
    public final int left, top, right, bottom;

    public HarnessObservation(String id, String packageName, String tree, Set<String> nodeIds,
                              int left, int top, int right, int bottom) {
        if (kotlin.text.StringsKt.isBlank(id) || left < 0 || top < 0 || right <= left || bottom <= top) {
            throw new IllegalArgumentException("Invalid observation ID or bounds");
        }
        this.id = id;
        this.packageName = packageName;
        this.tree = tree;
        this.nodeIds = Collections.unmodifiableSet(new LinkedHashSet<>(nodeIds));
        this.left = left;
        this.top = top;
        this.right = right;
        this.bottom = bottom;
    }
}
