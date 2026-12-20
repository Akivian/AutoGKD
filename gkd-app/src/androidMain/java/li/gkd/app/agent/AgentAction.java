package li.gkd.app.agent;

/** One atomic action. Node identifiers are valid only for their observation. */
public final class AgentAction {
    public enum Type { CLICK, LONG_PRESS, INPUT, BACK, SWIPE, WAIT, OPEN_APP }

    public final Type type;
    public final String observationId;
    public final String nodeId;
    public final String text;
    public final String appName;
    public final int startX;
    public final int startY;
    public final int endX;
    public final int endY;
    public final long durationMillis;

    private AgentAction(Type type, String observationId, String nodeId, String text,
                        String appName, int startX, int startY, int endX, int endY,
                        long durationMillis) {
        this.type = type;
        this.observationId = observationId;
        this.nodeId = nodeId;
        this.text = text;
        this.appName = appName;
        this.startX = startX;
        this.startY = startY;
        this.endX = endX;
        this.endY = endY;
        this.durationMillis = durationMillis;
    }

    public static AgentAction click(String observationId, String nodeId) {
        return nodeAction(Type.CLICK, observationId, nodeId, null);
    }

    public static AgentAction longPress(String observationId, String nodeId) {
        return nodeAction(Type.LONG_PRESS, observationId, nodeId, null);
    }

    public static AgentAction input(String observationId, String nodeId, String text) {
        return nodeAction(Type.INPUT, observationId, nodeId, text);
    }

    private static AgentAction nodeAction(Type type, String observationId, String nodeId, String text) {
        return new AgentAction(type, observationId, nodeId, text, null, 0, 0, 0, 0, 0);
    }

    public static AgentAction back() {
        return new AgentAction(Type.BACK, null, null, null, null, 0, 0, 0, 0, 0);
    }

    /** Absolute screen coordinates in pixels. */
    public static AgentAction swipe(int startX, int startY, int endX, int endY, long durationMillis) {
        return new AgentAction(Type.SWIPE, null, null, null, null,
                startX, startY, endX, endY, durationMillis);
    }

    public static AgentAction waitFor(long durationMillis) {
        return new AgentAction(Type.WAIT, null, null, null, null, 0, 0, 0, 0, durationMillis);
    }

    public static AgentAction openApp(String appName) {
        return new AgentAction(Type.OPEN_APP, null, null, null, appName, 0, 0, 0, 0, 0);
    }

    /** Validation at the execution boundary; no action is issued on invalid parameters. */
    public String validationError() {
        switch (type) {
            case CLICK:
            case LONG_PRESS:
            case INPUT:
                if (isBlank(observationId) || isBlank(nodeId)) {
                    return "observationId and nodeId are required";
                }
                // Empty text is valid: it clears the field.
                if (type == Type.INPUT && text == null) {
                    return "text is required";
                }
                return null;
            case SWIPE:
                if (startX < 0 || startY < 0 || endX < 0 || endY < 0) {
                    return "swipe coordinates must be non-negative";
                }
                if (startX == endX && startY == endY) {
                    return "swipe endpoints must be different";
                }
                return durationMillis < 1 || durationMillis > 10_000
                        ? "swipe duration must be 1..10000 ms" : null;
            case WAIT:
                return durationMillis < 0 || durationMillis > 60_000
                        ? "wait duration must be 0..60000 ms" : null;
            case OPEN_APP:
                return isBlank(appName) ? "app name or package is required" : null;
            case BACK:
                return null;
            default:
                return "unsupported action type";
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
