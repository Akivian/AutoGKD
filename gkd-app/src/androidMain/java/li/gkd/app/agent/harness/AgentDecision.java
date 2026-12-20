package li.gkd.app.agent.harness;

import li.gkd.app.agent.AgentAction;

/** Only a validated decision may leave the parser. A terminal decision never enters Action. */
public abstract class AgentDecision {
    private AgentDecision() {}

    public static final class Act extends AgentDecision {
        public final AgentAction action;
        public final String reason;
        public final String memory;
        public final String direction;

        Act(AgentAction action, String reason, String memory, String direction) {
            this.action = action;
            this.reason = reason;
            this.memory = memory;
            this.direction = direction;
        }
    }

    public static final class Finish extends AgentDecision {
        public final String answer;
        public final String evidence;

        Finish(String answer, String evidence) {
            this.answer = answer;
            this.evidence = evidence;
        }
    }

    public static final class Fail extends AgentDecision {
        public final String reason;

        Fail(String reason) {
            this.reason = reason;
        }
    }
}
