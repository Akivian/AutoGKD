package li.gkd.app.agent;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

import li.gkd.app.model.AppInfo;
import li.gkd.app.model.AppInventory;

/** Read-only app candidates from GKD's app catalog. Launching stays in OPEN_APP. */
public final class AgentAppDiscovery {
    private AgentAppDiscovery() {
    }

    /** Explicit launcher Intent whose component belongs to the package, or null. */
    public static Intent launchIntent(PackageManager packageManager, String packageName) {
        Intent intent = packageManager.getLaunchIntentForPackage(packageName);
        if (intent == null || intent.getComponent() == null
                || !packageName.equals(intent.getComponent().getPackageName())
                || (intent.getPackage() != null && !packageName.equals(intent.getPackage()))) {
            return null;
        }
        return intent;
    }

    /**
     * Primary-user apps that are not hidden and still have a launch entry. Other users'
     * apps are excluded because startActivity targets the current user. The host app
     * itself is never a task target. Same-label apps are all kept, ordered by label and then package.
     */
    public static List<AgentAppCandidate> candidates(AppInventory inventory, Context context) {
        PackageManager packageManager = context.getPackageManager();
        List<AgentAppCandidate> result = new ArrayList<>();
        for (AppInfo info : inventory.getApps()) {
            if (info.getHidden() || info.getId().equals(context.getPackageName())
                    || launchIntent(packageManager, info.getId()) == null) {
                continue;
            }
            result.add(new AgentAppCandidate(info.getName(), info.getId()));
        }
        Collator collator = Collator.getInstance(Locale.CHINESE);
        result.sort(Comparator.<AgentAppCandidate, String>comparing(c -> c.label, collator)
                .thenComparing(c -> c.packageName));
        return result;
    }
}
