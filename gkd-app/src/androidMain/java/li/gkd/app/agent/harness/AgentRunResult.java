package li.gkd.app.agent.harness;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import li.gkd.app.agent.AgentAction;
import li.gkd.app.agent.AgentActionResult;

/** Cancellation and overall timeout propagate to the owning runtime instead of becoming failures. */
public final class AgentRunResult {
    public enum End {
        MODEL_FINISHED, MODEL_FAILED, STEP_LIMIT, NO_PROGRESS, INVALID_DECISION,
        MODEL_ERROR, OBSERVATION_ERROR, EXECUTION_ERROR, OUT_OF_SCOPE, DISPATCH_DENIED
    }

    public static final class Step {
        public final AgentAction.Type type;
        public final String target;
        public final AgentActionResult.Code code;
        public final long elapsedMillis;

        Step(AgentDecision.Act act, AgentActionResult result) {
            AgentAction a = act.action;
            type = a.type;
            if (a.nodeId != null) target = a.nodeId;
            else if (a.appName != null) target = a.appName;
            else if (act.direction != null) target = act.direction;
            else if (type == AgentAction.Type.WAIT) target = a.durationMillis + "ms";
            else target = "";
            code = result.code;
            elapsedMillis = result.elapsedMillis;
        }
    }

    /** Null counts mean no provider usage data. Includes rejected decisions and transport retries. */
    public static final class Call {
        public final String model;
        public final int attempt;
        public final long elapsedMillis;
        public final Long promptTokens, completionTokens, cachedTokens;
        public final String error;

        public Call(String model, int attempt, long elapsedMillis, Long promptTokens,
                    Long completionTokens, Long cachedTokens, String error) {
            this.model = model;
            this.attempt = attempt;
            this.elapsedMillis = elapsedMillis;
            this.promptTokens = promptTokens;
            this.completionTokens = completionTokens;
            this.cachedTokens = cachedTokens;
            this.error = error;
        }
    }

    public final End end;
    public final String detail;
    public final String evidence;
    public final List<Step> steps;
    public final List<Call> calls;
    public final long elapsedMillis;

    AgentRunResult(End end, String detail, String evidence, List<Step> steps,
                   List<Call> calls, long elapsedMillis) {
        this.end = end;
        this.detail = detail;
        this.evidence = evidence;
        this.steps = Collections.unmodifiableList(new ArrayList<>(steps));
        this.calls = Collections.unmodifiableList(new ArrayList<>(calls));
        this.elapsedMillis = elapsedMillis;
    }
}
