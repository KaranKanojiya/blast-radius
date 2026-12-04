package dev.blastradius.agent.tools;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.stereotype.Component;

import dev.blastradius.agent.timeline.Timeline;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The Blast Radius MCP tools as seen by the agent.
 *
 * <p>The workflow calls tools directly by name. The model only ever receives the read-only
 * tools (descriptions without "[changes the system]"), wrapped so each call shows up on the
 * timeline and a per-investigation budget stops runaway tool loops. Changes happen only in
 * workflow code, after a human approves them.
 */
@Component
public class McpTools {

    private static final String CHANGES_MARKER = "[changes the system]";
    private final Map<String, ToolCallback> byName = new LinkedHashMap<>();
    private final Timeline timeline;
    private final JsonMapper json = JsonMapper.builder().build();

    public McpTools(List<ToolCallbackProvider> providers, Timeline timeline) {
        this.timeline = timeline;
        for (ToolCallbackProvider p : providers) {
            for (ToolCallback cb : p.getToolCallbacks()) {
                byName.put(shortName(cb.getToolDefinition().name()), cb);
            }
        }
    }

    public List<String> names() {
        return List.copyOf(byName.keySet());
    }

    /** Call a tool from workflow code and return its text result. Throws on tool errors. */
    public String call(String tool, Map<String, Object> args) {
        ToolCallback cb = byName.get(tool);
        if (cb == null) {
            throw new IllegalStateException("MCP tool '" + tool + "' is not available; connected tools: " + byName.keySet());
        }
        return unwrap(cb.call(json.writeValueAsString(args)));
    }

    public JsonNode callJson(String tool, Map<String, Object> args) {
        return json.readTree(call(tool, args));
    }

    /** Read-only tools for the model, each call recorded on the timeline, with a shared call budget. */
    public List<ToolCallback> readOnlyForModel(int budget) {
        AtomicInteger used = new AtomicInteger();
        List<ToolCallback> out = new ArrayList<>();
        byName.forEach((name, cb) -> {
            if (!cb.getToolDefinition().description().contains(CHANGES_MARKER)) {
                out.add(new Observed(name, cb, used, budget));
            }
        });
        return out;
    }

    private String unwrap(String raw) {
        try {
            JsonNode node = json.readTree(raw);
            if (node.isArray() && !node.isEmpty() && node.get(0).has("text")) {
                return node.get(0).get("text").asString();
            }
        } catch (RuntimeException ignored) {
            // plain text result
        }
        return raw;
    }

    private static String shortName(String name) {
        int i = name.lastIndexOf("blast_radius_");
        return i >= 0 ? name.substring(i + "blast_radius_".length()) : name;
    }

    private final class Observed implements ToolCallback {
        private final String name;
        private final ToolCallback delegate;
        private final AtomicInteger used;
        private final int budget;

        Observed(String name, ToolCallback delegate, AtomicInteger used, int budget) {
            this.name = name;
            this.delegate = delegate;
            this.used = used;
            this.budget = budget;
        }

        @Override
        public ToolDefinition getToolDefinition() {
            ToolDefinition d = delegate.getToolDefinition();
            return ToolDefinition.builder().name(name).description(d.description()).inputSchema(d.inputSchema()).build();
        }

        @Override
        public String call(String toolInput) {
            return call(toolInput, null);
        }

        @Override
        public String call(String toolInput, ToolContext context) {
            if (used.incrementAndGet() > budget) {
                if (used.get() == budget + 1) {
                    timeline.emit("warning", "Tool budget reached", "The model asked for more than " + budget + " tool calls.", Map.of("tool", name));
                }
                return "Tool budget exhausted. Do not call more tools; write your findings now from the evidence you have.";
            }
            timeline.emit("tool", name, toolInput, Map.of("tool", name, "args", toolInput));
            String result;
            try {
                result = unwrap(delegate.call(toolInput));
            } catch (RuntimeException e) {
                result = "Tool error: " + e.getMessage();
            }
            timeline.emit("result", name, abbreviate(result), Map.of("tool", name));
            return result;
        }
    }

    static String abbreviate(String s) {
        return s.length() <= 1500 ? s : s.substring(0, 1500) + " …";
    }
}
