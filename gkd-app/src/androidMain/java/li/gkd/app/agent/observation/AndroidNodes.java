package li.gkd.app.agent.observation;

import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;

/** Attributes are local. The caller supplies child access through its shared node reader. */
@FunctionalInterface
interface AndroidNodes extends RawTree.Reader<AccessibilityNodeInfo> {
    @Override
    default RawTree.Node snapshot(AccessibilityNodeInfo node) {
        Rect bounds = new Rect();
        node.getBoundsInScreen(bounds);
        boolean password = node.isPassword();
        return new RawTree.Node(
                string(node.getPackageName()), node.getWindowId(), node.getChildCount(),
                string(node.getClassName()), node.getViewIdResourceName(),
                password ? null : string(node.getText()),
                password ? null : string(node.getContentDescription()),
                bounds.left, bounds.top, bounds.right, bounds.bottom,
                node.isVisibleToUser(), node.isEnabled(), node.isClickable(), node.isEditable(),
                password, node.isCheckable() ? node.isChecked() : null, node.isSelected(),
                node.isLongClickable());
    }

    private static String string(CharSequence value) {
        return value == null ? null : value.toString();
    }
}
