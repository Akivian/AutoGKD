package li.gkd.app.agent;

/** Result of dispatching an atomic action, independently of task completion. */
public final class AgentActionResult {
    public enum Code {
        SUCCESS,
        INVALID_ARGUMENT,
        SERVICE_UNAVAILABLE,
        BUSY,
        NODE_NOT_FOUND,
        NODE_READ_UNAVAILABLE,
        STALE_NODE,
        NODE_NOT_ACTIONABLE,
        SCREEN_UNAVAILABLE,
        OUT_OF_BOUNDS,
        PACKAGE_NOT_FOUND,
        PERMISSION_DENIED,
        ACTION_REJECTED,
        EXECUTION_ERROR,
        FOREGROUND_CHANGED
    }

    public final Code code;
    public final String message;
    public final long elapsedMillis;

    private AgentActionResult(Code code, String message, long elapsedMillis) {
        this.code = code;
        this.message = message;
        this.elapsedMillis = elapsedMillis;
    }

    public boolean isSuccess() {
        return code == Code.SUCCESS;
    }

    public static AgentActionResult success() {
        return new AgentActionResult(Code.SUCCESS, "Action completed or dispatched", 0);
    }

    public static AgentActionResult failure(Code code, String message) {
        if (code == null || code == Code.SUCCESS) {
            throw new IllegalArgumentException("A failure code is required");
        }
        return new AgentActionResult(code, message, 0);
    }

    public AgentActionResult withElapsedMillis(long elapsedMillis) {
        return new AgentActionResult(code, message, elapsedMillis);
    }
}
