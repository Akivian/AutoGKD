package li.gkd.app.agent;

/** A device app that the current user can launch. Labels are not unique. */
public final class AgentAppCandidate {
    public final String label;
    public final String packageName;

    public AgentAppCandidate(String label, String packageName) {
        this.label = label;
        this.packageName = packageName;
    }
}
