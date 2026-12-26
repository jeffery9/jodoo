package jodoo.core.agent;

import java.util.List;
import java.util.Map;

/** LLM-agnostic model provider SPI: one synchronous completion step. */
public interface ModelProvider {
    /** One conversation turn; toolCallId identifies a tool result, toolCalls an assistant request. */
    record Message(String role, String content, String toolCallId, List<ToolCall> toolCalls) {
        public Message(String role, String content) { this(role, content, null, List.of()); }
    }
    /** One requested tool call; id is the provider's correlation id for the result turn. */
    record ToolCall(String id, String name, String argumentsJson) {
        public ToolCall(String name, String argumentsJson) { this("", name, argumentsJson); }
    }
    record ToolSpec(String name, String description, Map<String, Object> parameters) {}
    record Reply(String content, List<ToolCall> toolCalls) {}

    /** Returns assistant text and/or tool calls. Model output is untrusted data only. */
    Reply complete(String system, List<Message> messages, List<ToolSpec> tools) throws Exception;

    static Reply text(String content) { return new Reply(content, List.of()); }
}
