package li.gkd.app.agent;

import android.app.Application;
import android.content.ComponentName;
import android.content.Intent;
import android.content.IntentFilter;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowPackageManager;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import li.gkd.app.model.AppInfo;
import li.gkd.app.model.AppInventory;

import static org.junit.Assert.assertEquals;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {26, 33}, application = Application.class, manifest = Config.NONE)
public class AgentAppDiscoveryTest {
    private final Application app = RuntimeEnvironment.getApplication();
    private final ShadowPackageManager packages = Shadows.shadowOf(app.getPackageManager());

    private void installLauncher(String packageName) {
        ComponentName activity = new ComponentName(packageName, packageName + ".MainActivity");
        packages.addActivityIfNotPresent(activity);
        IntentFilter filter = new IntentFilter(Intent.ACTION_MAIN);
        filter.addCategory(Intent.CATEGORY_LAUNCHER);
        packages.addIntentFilterForActivity(activity, filter);
    }

    private static AppInfo info(String packageName, String label, boolean hidden, int userId) {
        return new AppInfo(packageName, label, 1, "1.0", false, 0L, hidden, userId);
    }

    private static List<String> describe(List<AgentAppCandidate> candidates) {
        List<String> result = new ArrayList<>();
        for (AgentAppCandidate c : candidates) result.add(c.label + "=" + c.packageName);
        return result;
    }

    /** Only launchable primary-user apps other than the host are offered; duplicate labels stay distinct. */
    @Test
    public void offersLaunchableAppsAndKeepsSameLabels() {
        installLauncher(app.getPackageName());
        installLauncher("org.example.camera2");
        installLauncher("org.example.camera");
        installLauncher("org.example.settings");
        installLauncher("org.example.hidden");
        installLauncher("org.example.work");
        packages.addActivityIfNotPresent(new ComponentName("org.example.service", "ServiceActivity"));

        AppInventory inventory = new AppInventory(0, Arrays.asList(
                info(app.getPackageName(), "AutoGKD", false, 0),
                info("org.example.settings", "Settings", false, 0),
                info("org.example.camera2", "Camera", false, 0),
                info("org.example.camera", "Camera", false, 0),
                info("org.example.hidden", "Hidden", true, 0),
                info("org.example.service", "No entry", false, 0),
                info("org.example.removed", "Uninstalled", false, 0)),
                Collections.emptyList(),
                Collections.singletonList(info("org.example.work", "Work", false, 10)));

        assertEquals(Arrays.asList(
                        "Camera=org.example.camera",
                        "Camera=org.example.camera2",
                        "Settings=org.example.settings"),
                describe(AgentAppDiscovery.candidates(inventory, app)));
    }
}
