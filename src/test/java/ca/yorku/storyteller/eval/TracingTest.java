package ca.yorku.storyteller.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ca.yorku.storyteller.agent.tools.ToolCall;
import ca.yorku.storyteller.agent.tools.ToolResult;
import ca.yorku.storyteller.agent.tools.SearchLoreTool;
import ca.yorku.storyteller.llm.FakeLLMClient;
import ca.yorku.storyteller.llm.LLMException;
import ca.yorku.storyteller.llm.LLMMessage;
import ca.yorku.storyteller.llm.LLMRequest;
import ca.yorku.storyteller.llm.LLMResponse;
import ca.yorku.storyteller.llm.LLMToolCall;
import ca.yorku.storyteller.llm.LLMToolResult;
import ca.yorku.storyteller.model.LoreEntry;
import ca.yorku.storyteller.model.StorySession;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The evidence the evaluation records: GenAI chat spans from TracingLLMClient, execute_tool spans from
 * TracingToolRegistry, and the OTLP settings check in EvalTrace (Stage 3).
 */
class TracingTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final List<SpanData> spans = new CopyOnWriteArrayList<>();
    private SdkTracerProvider provider;
    private final EvalTelemetry telemetry = new EvalTelemetry();

    @BeforeEach
    void setUp() {
        SpanExporter collect = new SpanExporter() {
            @Override
            public CompletableResultCode export(Collection<SpanData> batch) {
                spans.addAll(batch);
                return CompletableResultCode.ofSuccess();
            }

            @Override
            public CompletableResultCode flush() {
                return CompletableResultCode.ofSuccess();
            }

            @Override
            public CompletableResultCode shutdown() {
                return CompletableResultCode.ofSuccess();
            }
        };
        provider = SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(collect)).build();
        telemetry.use(provider.get("test"));
    }

    @AfterEach
    void tearDown() {
        provider.close();
    }

    private static String attr(SpanData span, String key) {
        return span.getAttributes().get(AttributeKey.stringKey(key));
    }

    @Test
    void aModelCallIsRecordedAsAChatSpanWithItsMessagesAndUsage() throws Exception {
        FakeLLMClient fake = new FakeLLMClient();
        fake.enqueue(new LLMResponse("", false, List.of(new LLMToolCall("t1", "search_lore", Map.of("query", "crown"))),
                "tool_use", 120, 15, LLMMessage.assistant("", List.of(), null)));
        TracingLLMClient llm = new TracingLLMClient(fake, "claude-test", telemetry);
        LLMRequest request = new LLMRequest("Be a storyteller.", List.of(
                LLMMessage.user("I look around."),
                LLMMessage.assistant("Hmm.", List.of(new LLMToolCall("t0", "get_character", Map.of("name", "Mira"))), null),
                LLMMessage.toolResults(List.of(new LLMToolResult("t0", "Mira: a courier", false)))), List.of());

        LLMResponse reply = llm.generate(request);

        assertTrue(reply.hasToolCalls(), "the reply is passed through unchanged");
        assertEquals(1, spans.size());
        SpanData span = spans.get(0);
        assertEquals("chat claude-test", span.getName());
        assertEquals("chat", attr(span, "gen_ai.operation.name"));
        assertEquals("anthropic", attr(span, "gen_ai.provider.name"));
        assertEquals("claude-test", attr(span, "gen_ai.request.model"));
        assertEquals(120L, span.getAttributes().get(AttributeKey.longKey("gen_ai.usage.input_tokens")));
        assertEquals(StatusCode.OK, span.getStatus().getStatusCode());

        JsonNode in = JSON.readTree(attr(span, "gen_ai.input.messages"));
        assertEquals(List.of("system", "user", "assistant", "tool"),
                List.of(in.get(0).get("role").asText(), in.get(1).get("role").asText(),
                        in.get(2).get("role").asText(), in.get(3).get("role").asText()));
        assertEquals("get_character", in.get(2).get("tool_calls").get(0).get("function").get("name").asText());
        assertEquals("t0", in.get(3).get("tool_call_id").asText());
        JsonNode out = JSON.readTree(attr(span, "gen_ai.output.messages"));
        assertEquals("{\"query\":\"crown\"}", out.get(0).get("tool_calls").get(0).get("function").get("arguments").asText());
    }

    @Test
    void aFailedModelCallIsRecordedAsAnErrorAndRethrown() {
        FakeLLMClient fake = new FakeLLMClient();
        fake.enqueueFailure(new LLMException("down"));
        TracingLLMClient llm = new TracingLLMClient(fake, "m", telemetry);
        assertThrows(LLMException.class, () -> llm.generate(new LLMRequest("", List.of(LLMMessage.user("x")), List.of())));
        assertEquals(StatusCode.ERROR, spans.get(0).getStatus().getStatusCode());
        assertEquals(null, attr(spans.get(0), "gen_ai.output.messages"), "no reply, so no output is claimed");
    }

    @Test
    void aRefusalIsMarkedInTheOutput() throws Exception {
        FakeLLMClient fake = new FakeLLMClient();
        fake.enqueue(LLMResponse.ofRefusal());
        new TracingLLMClient(fake, "m", telemetry).generate(new LLMRequest("", List.of(LLMMessage.user("x")), List.of()));
        JsonNode out = JSON.readTree(attr(spans.get(0), "gen_ai.output.messages"));
        assertEquals("refusal", out.get(0).get("finish_reason").asText());
    }

    @Test
    void anExecutedToolIsRecordedWithItsArgumentsAndResult() throws Exception {
        TracingToolRegistry registry = new TracingToolRegistry(telemetry);
        registry.register(new SearchLoreTool());
        StorySession session = new StorySession("s");
        session.getLoreBook().add(new LoreEntry(null, "Ember Crown", "Burns the unworthy.", List.of(), true));

        ToolResult ok = registry.execute(new ToolCall("c1", "search_lore", Map.of("query", "crown")), session);
        ToolResult bad = registry.execute(new ToolCall("c2", "fly", Map.of()), session);

        assertTrue(ok.success());
        assertFalse(bad.success(), "validation is unchanged by tracing");
        assertEquals(2, spans.size());
        SpanData first = spans.get(0);
        assertEquals("execute_tool", attr(first, "gen_ai.operation.name"));
        assertEquals("search_lore", attr(first, "gen_ai.tool.name"));
        assertEquals("c1", attr(first, "gen_ai.tool.call.id"));
        assertEquals("{\"query\":\"crown\"}", attr(first, "gen_ai.tool.call.arguments"));
        assertTrue(JSON.readTree(attr(first, "gen_ai.tool.call.result")).get("content").asText().contains("Ember Crown"));
        assertEquals(StatusCode.OK, first.getStatus().getStatusCode());
        assertEquals(StatusCode.ERROR, spans.get(1).getStatus().getStatusCode());
    }

    @Test
    void withoutAnInputTraceNothingIsRecorded() {
        telemetry.reset();
        FakeLLMClient fake = new FakeLLMClient();
        fake.enqueue(LLMResponse.ofText("ok"));
        new TracingLLMClient(fake, "m", telemetry).generate(new LLMRequest("", List.of(LLMMessage.user("x")), List.of()));
        assertTrue(spans.isEmpty());
    }

    // ---- EvalTrace settings ----

    private static Map<String, String> settings(String endpoint, String protocol, String headers) {
        return Map.of(EvalTrace.ENDPOINT, endpoint, EvalTrace.PROTOCOL, protocol, EvalTrace.HEADERS, headers);
    }

    @Test
    void theRunnersSettingsGiveTheAuthorizationHeader() {
        assertEquals("Bearer abc", EvalTrace.checkSettings(settings("http://127.0.0.1:4318/v1/traces", "http/protobuf",
                "Authorization=Bearer abc")));
    }

    @Test
    void otherSettingsAreRejected() {
        assertThrows(IllegalStateException.class, () -> EvalTrace.checkSettings(settings("", "http/protobuf", "Authorization=Bearer a")));
        assertThrows(IllegalStateException.class, () -> EvalTrace.checkSettings(settings("http://x", "grpc", "Authorization=Bearer a")));
        assertThrows(IllegalStateException.class, () -> EvalTrace.checkSettings(settings("http://x", "http/protobuf", "Authorization=Basic a")));
        assertThrows(IllegalStateException.class, () -> EvalTrace.checkSettings(Map.of(EvalTrace.ENDPOINT, "http://x")));
    }

    @Test
    void anInputWithoutSettingsHasANoopTraceThatIsNeverReportedAsDelivered() {
        try (EvalTrace trace = EvalTrace.fromSettings(Map.of())) {
            trace.tracer().spanBuilder("x").startSpan().end();
            assertFalse(trace.delivered());
        }
    }

    @Test
    void anUnreachableReceiverIsReportedAsNotDelivered() {
        try (EvalTrace trace = EvalTrace.fromSettings(settings("http://127.0.0.1:9/v1/traces", "http/protobuf",
                "Authorization=Bearer test"))) {
            trace.tracer().spanBuilder("x").startSpan().end();
            assertFalse(trace.delivered(), "export is checked, never assumed");
        }
    }
}
