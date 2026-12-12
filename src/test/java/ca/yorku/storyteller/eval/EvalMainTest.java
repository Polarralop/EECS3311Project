package ca.yorku.storyteller.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ca.yorku.storyteller.agent.StoryAgent;
import ca.yorku.storyteller.controller.StoryController;
import ca.yorku.storyteller.llm.FakeLLMClient;
import ca.yorku.storyteller.llm.LLMResponse;
import ca.yorku.storyteller.persistence.JsonSessionRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Integration test of the evaluation loop: JSON lines in, the real controller and agent (over
 * FakeLLMClient) in one session, JSON lines out with matching ids, diagnostics on stderr only (Stage 3).
 */
class EvalMainTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    Path dir;

    private FakeLLMClient llm;
    private EvalSession session;
    private final StringWriter stdout = new StringWriter();
    private final ByteArrayOutputStream stderr = new ByteArrayOutputStream();

    @BeforeEach
    void setUp() {
        llm = new FakeLLMClient();
        EvalTelemetry telemetry = new EvalTelemetry();
        StoryAgent agent = StoryAgent.create(new TracingLLMClient(llm, "test-model", telemetry),
                new TracingToolRegistry(telemetry));
        session = new EvalSession(new StoryController(new JsonSessionRepository(dir), agent));
    }

    private int run(String... lines) {
        BufferedReader in = new BufferedReader(new StringReader(String.join("\n", lines) + "\n"));
        return EvalMain.run(session, new EvalTelemetry(), in, new PrintWriter(stdout, true),
                new PrintStream(stderr, true, StandardCharsets.UTF_8));
    }

    private List<JsonNode> responses() throws Exception {
        List<JsonNode> nodes = new ArrayList<>();
        for (String line : stdout.toString().split("\\R")) {
            if (!line.isEmpty()) {
                nodes.add(JSON.readTree(line));
            }
        }
        return nodes;
    }

    @Test
    void eachInputGetsOneResponseWithItsIdAndStateCarriesAcrossInputs() throws Exception {
        llm.enqueue(LLMResponse.ofText("{\"title\": \"Heist\", \"premise\": \"A theft.\", \"setting\": \"A city\"}"))
                .enqueue(LLMResponse.ofText("{\"events\": [\"A betrayal.\"]}")).enqueue(LLMResponse.ofText("The lamps of the city flicker as the story opens."))
                .enqueue(LLMResponse.ofText("You climb.\nThe wall is warm."));
        int code = run("{\"id\":\"1\",\"input\":\"A heist story.\"}",
                "{\"id\":\"2\",\"input\":\"I climb the wall.\"}",
                "{\"id\":\"3\",\"input\":\"/status\"}");

        assertEquals(0, code);
        List<JsonNode> out = responses();
        assertEquals(3, out.size(), "one response line per input, even when the output has newlines");
        assertEquals(List.of("1", "2", "3"), out.stream().map(n -> n.get("id").asText()).toList());
        assertTrue(out.get(0).get("output").asText().startsWith("Started a new story: Heist"));
        assertEquals("You climb.\nThe wall is warm.", out.get(1).get("output").asText());
        assertTrue(out.get(2).get("output").asText().contains("Turns: 1"), "the third input sees the second's turn");
        assertFalse(out.get(0).get("telemetry_export_ok").asBoolean(), "no trace settings, so no export is claimed");
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("finished after 3 inputs"));
    }

    @Test
    void userErrorsAreAnsweredAndTheSessionContinues() throws Exception {
        int code = run("{\"id\":\"a\",\"input\":\"/do climb\"}", "{\"id\":\"b\",\"input\":\"\"}",
                "{\"id\":\"c\",\"input\":\"/help\"}");
        assertEquals(0, code);
        List<JsonNode> out = responses();
        assertEquals("Error: Start the story first.", out.get(0).get("output").asText());
        assertTrue(out.get(1).get("output").asText().startsWith("Error:"));
        assertEquals("c", out.get(2).get("id").asText());
    }

    @Test
    void aMalformedLineStopsWithExitCodeOneAfterTheEarlierAnswers() throws Exception {
        int code = run("{\"id\":\"1\",\"input\":\"/help\"}", "this is not json", "{\"id\":\"3\",\"input\":\"/help\"}");
        assertEquals(1, code);
        assertEquals(1, responses().size(), "nothing is written for the bad line or after it");
        String err = stderr.toString(StandardCharsets.UTF_8);
        assertTrue(err.contains("input line 2"), err);
    }

    @Test
    void emptyInputEndsCleanlyWithNoOutput() {
        BufferedReader in = new BufferedReader(new StringReader(""));
        int code = EvalMain.run(session, new EvalTelemetry(), in, new PrintWriter(stdout, true),
                new PrintStream(stderr, true, StandardCharsets.UTF_8));
        assertEquals(0, code);
        assertEquals("", stdout.toString());
    }

    @Test
    void badTraceSettingsAreAnExecutionFailure() {
        int code = run("{\"id\":\"1\",\"input\":\"/help\",\"otlp\":{\"OTEL_EXPORTER_OTLP_TRACES_PROTOCOL\":\"grpc\"}}");
        assertEquals(1, code);
        assertEquals("", stdout.toString());
    }

    @Test
    void stdoutHoldsOnlyJson() throws Exception {
        run("{\"id\":\"1\",\"input\":\"/help\"}", "{\"id\":\"2\",\"input\":\"/fly\"}");
        for (String line : stdout.toString().split("\\R")) {
            assertTrue(JSON.readTree(line).isObject(), line);
        }
    }
}
