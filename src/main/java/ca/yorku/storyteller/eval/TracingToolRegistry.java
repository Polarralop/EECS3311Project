package ca.yorku.storyteller.eval;

import ca.yorku.storyteller.agent.tools.ToolCall;
import ca.yorku.storyteller.agent.tools.ToolRegistry;
import ca.yorku.storyteller.agent.tools.ToolResult;
import ca.yorku.storyteller.model.StorySession;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Scope;

/**
 * The agent's tool registry, recording each executed tool call as a GenAI "execute_tool" span with the
 * validated arguments and the result the model received. Validation and execution are unchanged
 * (rule 2: the agent changes state only through tools the app runs).
 *
 * <p>Features: Stage 3 evaluation entry.
 */
final class TracingToolRegistry extends ToolRegistry {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final EvalTelemetry telemetry;

    TracingToolRegistry(EvalTelemetry telemetry) {
        this.telemetry = telemetry;
    }

    @Override
    public ToolResult execute(ToolCall call, StorySession session) {
        Span span = telemetry.tracer().spanBuilder("execute_tool " + call.toolName()).startSpan();
        span.setAttribute("gen_ai.operation.name", "execute_tool");
        span.setAttribute("gen_ai.tool.name", call.toolName());
        span.setAttribute("gen_ai.tool.type", "function");
        if (call.id() != null) {
            span.setAttribute("gen_ai.tool.call.id", call.id());
        }
        span.setAttribute("gen_ai.tool.call.arguments", JSON.valueToTree(call.arguments()).toString());
        try (Scope ignored = span.makeCurrent()) {
            ToolResult result = super.execute(call, session);
            span.setAttribute("gen_ai.tool.call.result", JSON.createObjectNode()
                    .put("success", result.success()).put("content", result.content()).toString());
            span.setStatus(result.success() ? StatusCode.OK : StatusCode.ERROR);
            return result;
        } catch (RuntimeException e) {
            span.setStatus(StatusCode.ERROR, e.getClass().getSimpleName());
            throw e;
        } finally {
            span.end();
        }
    }
}
