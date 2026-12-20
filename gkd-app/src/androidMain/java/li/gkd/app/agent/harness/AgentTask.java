package li.gkd.app.agent.harness;

import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.Set;

import li.gkd.app.agent.AgentAction;
import li.gkd.app.agent.AgentAppPackages;

/** Immutable run inputs. Runtime enforces the supplied limits at dispatch and owns cancellation. */
public final class AgentTask {
    public final String goal;
    public final Set<String> packages;
    public final Set<AgentAction.Type> actions;
    public final int maxSteps;
    public final long timeoutMillis;
    public final int historyLimit;

    public AgentTask(String goal, Set<String> packages, Set<AgentAction.Type> actions) {
        this(goal, packages, actions, 30, 300_000, 10);
    }

    public AgentTask(String goal, Set<String> packages, Set<AgentAction.Type> actions,
                     int maxSteps, long timeoutMillis, int historyLimit) {
        if (kotlin.text.StringsKt.isBlank(goal) || packages.isEmpty() || maxSteps < 1
                || timeoutMillis < 1 || historyLimit < 1) {
            throw new IllegalArgumentException("Missing goal, package scope or positive run limits");
        }
        this.goal = goal;
        this.packages = Collections.unmodifiableSet(new LinkedHashSet<>(packages));
        AgentAppPackages resolver = new AgentAppPackages(Collections.emptyMap());
        for (String name : this.packages) {
            if (name == null || !name.equals(resolver.resolve(name))) {
                throw new IllegalArgumentException("Scope must contain exact package names");
            }
        }
        EnumSet<AgentAction.Type> allowed = EnumSet.noneOf(AgentAction.Type.class);
        allowed.addAll(actions);
        this.actions = Collections.unmodifiableSet(allowed);
        this.maxSteps = maxSteps;
        this.timeoutMillis = timeoutMillis;
        this.historyLimit = historyLimit;
    }
}
