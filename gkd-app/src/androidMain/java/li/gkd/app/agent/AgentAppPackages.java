package li.gkd.app.agent;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** Resolves exact package names or explicitly configured app aliases. */
public final class AgentAppPackages {
    private static final Pattern PACKAGE = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)+");
    private final Map<String, String> aliases = new HashMap<>();

    public AgentAppPackages(Map<String, String> additionalAliases) {
        aliases.put("settings", "com.android.settings");
        aliases.put("设置", "com.android.settings");
        for (Map.Entry<String, String> entry : additionalAliases.entrySet()) {
            String alias = entry.getKey().trim().toLowerCase(Locale.ROOT);
            String packageName = entry.getValue();
            if (alias.isEmpty() || packageName == null || !PACKAGE.matcher(packageName).matches()) {
                throw new IllegalArgumentException("Invalid application alias");
            }
            aliases.put(alias, packageName);
        }
    }

    public String resolve(String name) {
        if (name == null) {
            return null;
        }
        String trimmed = name.trim();
        if (PACKAGE.matcher(trimmed).matches()) {
            return trimmed;
        }
        return aliases.get(trimmed.toLowerCase(Locale.ROOT));
    }
}
