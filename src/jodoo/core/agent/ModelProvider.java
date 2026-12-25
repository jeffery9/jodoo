package jodoo.core.agent;

import java.util.List;
import java.util.Map;

/** LLM-agnostic model provider SPI: one synchronous completion step. */
public interface ModelProvider {
    record Message(String role, String content) {}
    record ToolCall(String name, String argumentsJson) {}
    record ToolSpec(String name, String description, Map<String, Object> parameters) {}
    record Reply(String content, List<ToolCall> toolCalls) {}

    /** Returns assistant text and/or tool calls. Model output is untrusted data only. */
    Reply complete(String system, List<Message> messages, List<ToolSpec> tools) throws Exception;

    static Reply text(String content) { return new Reply(content, List.of()); }
}
