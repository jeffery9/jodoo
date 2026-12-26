package jodoo.core.agent;

import jodoo.core.store.Json;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Pure JDK OpenAI-compatible /chat/completions provider with bounded timeout. */
public final class OpenAiModelProvider implements ModelProvider {
    private final String endpoint;
    private final String model;
    private final String apiKey;
    private final long timeoutMillis;
    private final HttpClient client;

    public OpenAiModelProvider(String endpoint, String model, String apiKey, long timeoutMillis) {
        if (endpoint == null || !endpoint.startsWith("http"))
            throw new IllegalArgumentException("endpoint must be an http(s) URL");
        this.endpoint = endpoint;
        this.model = model == null || model.isBlank() ? "default" : model;
        this.apiKey = apiKey == null ? "" : apiKey;
        this.timeoutMillis = timeoutMillis;
        this.client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(Math.max(100, timeoutMillis))).build();
    }

    @Override
    @SuppressWarnings("unchecked")
    public Reply complete(String system, List<Message> messages, List<ToolSpec> tools) throws Exception {
        List<Map<String, Object>> wire = new ArrayList<>();
        if (system != null && !system.isBlank()) wire.add(Map.of("role", "system", "content", system));
        for (Message m : messages) {
            Map<String, Object> turn = new LinkedHashMap<>();
            turn.put("role", m.role());
            turn.put("content", m.content());
            if (m.toolCallId() != null && !m.toolCallId().isBlank())
                turn.put("tool_call_id", m.toolCallId());
            if (!m.toolCalls().isEmpty()) {
                List<Map<String, Object>> requested = new ArrayList<>();
                for (ToolCall c : m.toolCalls()) {
                    Map<String, Object> fn = new LinkedHashMap<>();
                    fn.put("name", c.name());
                    fn.put("arguments", c.argumentsJson() == null ? "{}" : c.argumentsJson());
                    requested.add(Map.of("id", c.id() == null ? "" : c.id(),
                            "type", "function", "function", fn));
                }
                turn.put("tool_calls", requested);
            }
            wire.add(turn);
        }
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("model", model);
        req.put("messages", wire);
        if (tools != null && !tools.isEmpty()) {
            List<Map<String, Object>> specs = new ArrayList<>();
            for (ToolSpec t : tools) {
                Map<String, Object> fn = new LinkedHashMap<>();
                fn.put("name", t.name());
                fn.put("description", t.description());
                fn.put("parameters", t.parameters());
                specs.add(Map.of("type", "function", "function", fn));
            }
            req.put("tools", specs);
            req.put("tool_choice", "auto");
        }
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(endpoint))
                .timeout(Duration.ofMillis(timeoutMillis))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(Json.stringify(req)));
        if (!apiKey.isBlank()) builder.header("Authorization", "Bearer " + apiKey);
        HttpResponse<String> response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300)
            throw new IllegalStateException("model provider returned HTTP " + response.statusCode());
        Map<String, Object> body = Json.object(response.body());
        List<?> choices = (List<?>) body.get("choices");
        if (choices == null || choices.isEmpty())
            throw new IllegalStateException("model provider returned no choices");
        Map<String, Object> message = (Map<String, Object>) ((Map<?, ?>) choices.get(0)).get("message");
        if (message == null) return ModelProvider.text("");
        Object contentObj = message.get("content");
        String content = contentObj == null ? null : String.valueOf(contentObj);
        List<ToolCall> calls = new ArrayList<>();
        if (message.get("tool_calls") instanceof List<?> rawCalls) {
            for (Object o : rawCalls) {
                if (!(o instanceof Map<?, ?> call) || !(call.get("function") instanceof Map<?, ?> fn))
                    continue;
                String name = fn.get("name") == null ? null : String.valueOf(fn.get("name"));
                String args = fn.get("arguments") == null ? "{}" : String.valueOf(fn.get("arguments"));
                String id = call.get("id") == null ? "" : String.valueOf(call.get("id"));
                if (name != null) calls.add(new ToolCall(id, name, args));
            }
        }
        return new ModelProvider.Reply(content, List.copyOf(calls));
    }
}
