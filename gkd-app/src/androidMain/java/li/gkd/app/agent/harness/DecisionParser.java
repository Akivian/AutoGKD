package li.gkd.app.agent.harness;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import kotlinx.serialization.SerializationException;
import kotlinx.serialization.json.Json;
import kotlinx.serialization.json.JsonElement;
import kotlinx.serialization.json.JsonObject;
import kotlinx.serialization.json.JsonPrimitive;
import li.gkd.app.agent.AgentAction;

/** Treat model output as external input. Never accept model-supplied observation IDs. */
public final class DecisionParser {
    private DecisionParser() {}

    public static AgentDecision parse(String response, HarnessObservation screen, AgentTask task) {
        JsonObject fields;
        try {
            fields = Json.Default.decodeFromString(DecisionFields.INSTANCE, response);
        } catch (SerializationException e) {
            throw new IllegalArgumentException("Return one flat JSON object with unique fields");
        }
        String name = required(fields, "action");
        if (name.equals("finish")) {
            allow(fields, "answer", "evidence");
            return new AgentDecision.Finish(required(fields, "answer"), required(fields, "evidence"));
        }
        if (name.equals("fail")) {
            allow(fields, "reason");
            return new AgentDecision.Fail(required(fields, "reason"));
        }

        AgentAction action;
        String direction = null;
        switch (name) {
            case "click":
            case "long_press":
            case "input":
                if (name.equals("input")) allow(fields, "nodeId", "text", "memory", "reason");
                else allow(fields, "nodeId", "memory", "reason");
                String node = required(fields, "nodeId");
                if (!screen.nodeIds.contains(node)) {
                    throw new IllegalArgumentException("Use a nodeId from the current screen");
                }
                if (name.equals("input")) action = AgentAction.input(screen.id, node, string(fields, "text"));
                else if (name.equals("click")) action = AgentAction.click(screen.id, node);
                else action = AgentAction.longPress(screen.id, node);
                break;
            case "back":
                allow(fields, "memory", "reason");
                action = AgentAction.back();
                break;
            case "wait":
                allow(fields, "durationMillis", "memory", "reason");
                JsonElement duration = fields.get("durationMillis");
                if (!(duration instanceof JsonPrimitive) || ((JsonPrimitive) duration).isString()
                        || !((JsonPrimitive) duration).getContent().matches("0|[1-9][0-9]{0,4}")) {
                    throw new IllegalArgumentException("durationMillis must be an integer from 0 to 60000");
                }
                action = AgentAction.waitFor(Long.parseLong(((JsonPrimitive) duration).getContent()));
                break;
            case "open_app":
                allow(fields, "appName", "memory", "reason");
                String pkg = required(fields, "appName");
                if (!task.packages.contains(pkg)) {
                    throw new IllegalArgumentException("Use an exact allowed package name");
                }
                action = AgentAction.openApp(pkg);
                break;
            case "swipe":
                allow(fields, "direction", "memory", "reason");
                direction = required(fields, "direction");
                action = swipe(screen, direction);
                break;
            default:
                throw new IllegalArgumentException("Unknown action. Choose an advertised action");
        }
        if (!task.actions.contains(action.type)) throw new IllegalArgumentException("Action not allowed");
        String invalid = action.validationError();
        if (invalid != null) throw new IllegalArgumentException(invalid);
        String memory = fields.containsKey("memory") ? string(fields, "memory") : null;
        if (memory != null && memory.length() > 1024) {
            throw new IllegalArgumentException("Keep memory within 1024 characters");
        }
        return new AgentDecision.Act(action, fields.containsKey("reason") ? string(fields, "reason") : null,
                memory, direction);
    }

    private static AgentAction swipe(HarnessObservation s, String direction) {
        int w = s.right - s.left, h = s.bottom - s.top;
        int x = s.left + w / 2, y = s.top + h / 2;
        int l = s.left + w / 5, r = s.right - 1 - w / 5;
        int t = s.top + h / 5, b = s.bottom - 1 - h / 5;
        switch (direction) {
            case "up": return AgentAction.swipe(x, b, x, t, 400);
            case "down": return AgentAction.swipe(x, t, x, b, 400);
            case "left": return AgentAction.swipe(r, y, l, y, 400);
            case "right": return AgentAction.swipe(l, y, r, y, 400);
            default: throw new IllegalArgumentException("Use up, down, left or right");
        }
    }

    private static String string(JsonObject fields, String field) {
        JsonElement value = fields.get(field);
        if (!(value instanceof JsonPrimitive) || !((JsonPrimitive) value).isString()) {
            throw new IllegalArgumentException(field + " must be a string");
        }
        return ((JsonPrimitive) value).getContent();
    }

    private static String required(JsonObject fields, String field) {
        String value = string(fields, field);
        if (kotlin.text.StringsKt.isBlank(value)) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }

    private static void allow(JsonObject fields, String... names) {
        Set<String> allowed = new HashSet<>(Arrays.asList(names));
        allowed.add("action");
        if (!allowed.containsAll(fields.keySet())) throw new IllegalArgumentException("Unexpected fields");
    }
}
