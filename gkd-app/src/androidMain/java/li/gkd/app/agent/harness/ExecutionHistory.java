package li.gkd.app.agent.harness;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import li.gkd.app.agent.AgentActionResult;

/** One instance per run. Raw tree and input text are never included in the result trace. */
final class ExecutionHistory {
    private final long started = System.nanoTime();
    private final List<AgentRunResult.Step> steps = new ArrayList<>();
    private final List<AgentRunResult.Call> calls = new ArrayList<>();
    private String memory = "";
    private HarnessObservation previousScreen;
    private String lastInput;
    private boolean sameAction;
    private int repeats;

    void record(AgentRunResult.Call call) {
        calls.add(call);
    }

    void record(HarnessObservation screen, AgentDecision.Act decision, AgentActionResult result) {
        if (decision.memory != null) memory = decision.memory;
        AgentRunResult.Step current = new AgentRunResult.Step(decision, result);
        AgentRunResult.Step previous = steps.isEmpty() ? null : steps.get(steps.size() - 1);
        sameAction = previous != null && previous.type == current.type
                && previous.target.equals(current.target) && previous.code == current.code
                && Objects.equals(lastInput, decision.action.text);
        previousScreen = screen;
        lastInput = decision.action.text;
        steps.add(current);
    }

    // Compare the post-action screen before counting a failed attempt to make progress.
    boolean stalled(HarnessObservation after) {
        if (previousScreen == null) return false;
        if (!previousScreen.packageName.equals(after.packageName) || !previousScreen.tree.equals(after.tree)) {
            repeats = 0;
        } else {
            repeats = sameAction ? repeats + 1 : 1;
        }
        previousScreen = null;
        return repeats >= 4;
    }

    String memory() {
        return memory;
    }

    String recent(int limit) {
        StringBuilder text = new StringBuilder();
        for (int i = Math.max(0, steps.size() - limit); i < steps.size(); i++) {
            AgentRunResult.Step s = steps.get(i);
            text.append(i + 1).append(". ").append(s.type).append(' ').append(s.target)
                    .append(" -> ").append(s.code).append('\n');
        }
        if (!steps.isEmpty()) {
            text.append(advice(steps.get(steps.size() - 1).code));
        }
        if (repeats >= 3) text.append(" Repeated action without progress. Change strategy or fail.");
        return text.toString();
    }

    private static String advice(AgentActionResult.Code code) {
        switch (code) {
            case NODE_NOT_FOUND:
            case STALE_NODE:
            case NODE_READ_UNAVAILABLE:
                return "Select a fresh target from this screen only.";
            case NODE_NOT_ACTIONABLE:
            case ACTION_REJECTED:
                return "Choose a different actionable control or scroll to reveal one.";
            case PACKAGE_NOT_FOUND:
                return "Check the allowed packages or explain why the app is unavailable.";
            case BUSY:
                return "Device busy. Check current state before choosing the next action.";
            case EXECUTION_ERROR:
                return "Outcome uncertain. Check for side effects before any further action.";
            default:
                return "";
        }
    }

    AgentRunResult finish(AgentRunResult.End end, String detail, String evidence) {
        return new AgentRunResult(end, detail, evidence, steps, calls,
                (System.nanoTime() - started) / 1_000_000);
    }
}
