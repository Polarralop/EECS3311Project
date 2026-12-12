package ca.yorku.storyteller.eval;

import ca.yorku.storyteller.llm.LLMClient;
import ca.yorku.storyteller.llm.LLMMessage;
import ca.yorku.storyteller.llm.LLMRequest;
import ca.yorku.storyteller.llm.LLMResponse;
import ca.yorku.storyteller.llm.LLMToolCall;
import ca.yorku.storyteller.llm.LLMToolResult;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Scope;

/**
 * Wraps the app's LLMClient and records each model call as an OpenTelemetry GenAI "chat" span with
 * the request and reply messages, so the KUMA judge can see what the model was asked and answered.
 * The Anthropic Java SDK has no automatic OTel instrumentation, so the course README's "supplement the
 * missing model observations around the actual LLM call" route is used. The call itself is unchanged.
 *
 * <p>Features: Stage 3 evaluation entry.
 * <p>Patterns: Decorator over the Adapter's Target (LLMClient).
 */
final class TracingLLMClient implements LLMClient {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final LLMClient delegate;
    private final String modelName;
    private final EvalTelemetry telemetry;

    TracingLLMClient(LLMClient delegate, String modelName, EvalTelemetry telemetry) {
        this.delegate = delegate;
        this.modelName = modelName;
        this.telemetry = telemetry;
    }

    @Override
    public LLMResponse generate(LLMRequest request) {
        Span span = telemetry.tracer().spanBuilder("chat " + modelName).startSpan();
        span.setAttribute("gen_ai.operation.name", "chat");
        span.setAttribute("gen_ai.provider.name", "anthropic");
        span.setAttribute("gen_ai.request.model", modelName);
        span.setAttribute("gen_ai.input.messages", inputMessages(request));
        try (Scope ignored = span.makeCurrent()) {
            LLMResponse reply = delegate.generate(request);
            span.setAttribute("gen_ai.output.messages", outputMessages(reply));
            span.setAttribute("gen_ai.usage.input_tokens", reply.getInputTokens());
            span.setAttribute("gen_ai.usage.output_tokens", reply.getOutputTokens());
            span.setStatus(StatusCode.OK);
            return reply;
        } catch (RuntimeException e) {
            span.setStatus(StatusCode.ERROR, e.getClass().getSimpleName());
            throw e;
        } finally {
            span.end();
        }
    }

    /** The system prompt and the conversation, as GenAI messages with role and content. */
    static String inputMessages(LLMRequest request) {
        ArrayNode messages = JSON.createArrayNode();
        if (!request.getSystemPrompt().isBlank()) {
            messages.addObject().put("role", "system").put("content", request.getSystemPrompt());
        }
        for (LLMMessage m : request.getMessages()) {
            if (m.getRole() == LLMMessage.Role.ASSISTANT) {
                messages.add(assistant(m.getText(), m));
            } else if (!m.getToolResults().isEmpty()) {
                for (LLMToolResult r : m.getToolResults()) {
                    messages.addObject().put("role", "tool").put("tool_call_id", r.toolCallId())
                            .put("content", r.content());
                }
            } else {
                messages.addObject().put("role", "user").put("content", m.getText());
            }
        }
        return messages.toString();
    }

    /** The model's reply as one assistant message (text and any tool calls). */
    static String outputMessages(LLMResponse reply) {
        ArrayNode messages = JSON.createArrayNode();
        ObjectNode message = messages.addObject().put("role", "assistant").put("content", reply.getText());
        addToolCalls(message, reply.getToolCalls());
        if (reply.isRefused()) {
            message.put("finish_reason", "refusal");
        }
        return messages.toString();
    }

    private static ObjectNode assistant(String text, LLMMessage m) {
        ObjectNode message = JSON.createObjectNode().put("role", "assistant").put("content", text);
        addToolCalls(message, m.getToolCalls());
        return message;
    }

    private static void addToolCalls(ObjectNode message, java.util.List<LLMToolCall> calls) {
        if (calls.isEmpty()) {
            return;
        }
        ArrayNode list = message.putArray("tool_calls");
        for (LLMToolCall c : calls) {
            ObjectNode call = list.addObject().put("id", c.id()).put("type", "function");
            call.putObject("function").put("name", c.name()).put("arguments", JSON.valueToTree(c.arguments()).toString());
        }
    }
}
