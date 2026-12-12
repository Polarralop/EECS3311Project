package ca.yorku.storyteller.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

/** The KUMA JSON-lines protocol: parsing requests and writing one-line responses (Stage 3). */
class EvalProtocolTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void aRunnerRequestIsParsedWithItsTraceSettings() {
        EvalProtocol.Request r = EvalProtocol.parse("{\"id\":\"3\",\"input\":\"I open the door.\",\"otlp\":{"
                + "\"OTEL_EXPORTER_OTLP_TRACES_ENDPOINT\":\"http://127.0.0.1:4318/v1/traces\","
                + "\"OTEL_EXPORTER_OTLP_TRACES_PROTOCOL\":\"http/protobuf\"}}");
        assertEquals("3", r.id());
        assertEquals("I open the door.", r.input());
        assertEquals("http/protobuf", r.otlp().get("OTEL_EXPORTER_OTLP_TRACES_PROTOCOL"));
        assertEquals(2, r.otlp().size());
    }

    @Test
    void otlpIsOptionalAndAnEmptyInputIsStillARequest() {
        EvalProtocol.Request r = EvalProtocol.parse("{\"id\":\"1\",\"input\":\"\"}");
        assertEquals("", r.input());
        assertTrue(r.otlp().isEmpty());
        assertTrue(EvalProtocol.parse("{\"id\":\"1\",\"input\":\"x\",\"otlp\":null}").otlp().isEmpty());
    }

    @Test
    void unicodeAndExtraFieldsAreAccepted() {
        EvalProtocol.Request r = EvalProtocol.parse("{\"id\":\"é1\",\"input\":\"Ça va? 🐉\",\"extra\":42}");
        assertEquals("é1", r.id());
        assertEquals("Ça va? 🐉", r.input());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "", "not json", "[1,2]", "\"text\"", "{}",
        "{\"input\":\"x\"}", "{\"id\":1,\"input\":\"x\"}", "{\"id\":\"\",\"input\":\"x\"}",
        "{\"id\":\"1\"}", "{\"id\":\"1\",\"input\":5}", "{\"id\":\"1\",\"input\":null}",
        "{\"id\":\"1\",\"input\":\"x\",\"otlp\":\"text\"}", "{\"id\":\"1\",\"input\":\"x\",\"otlp\":{\"A\":1}}"
    })
    void malformedRequestsAreRejected(String line) {
        assertThrows(IllegalArgumentException.class, () -> EvalProtocol.parse(line));
    }

    @Test
    void aNullLineIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> EvalProtocol.parse(null));
    }

    @Test
    void theResponseIsOneLineOfJsonWithTheSameId() throws Exception {
        String line = EvalProtocol.response("7", "First line.\nSecond \"quoted\" line.", true);
        assertFalse(line.contains("\n"), "a response must fit on one line");
        JsonNode node = JSON.readTree(line);
        assertEquals("7", node.get("id").asText());
        assertEquals("First line.\nSecond \"quoted\" line.", node.get("output").asText());
        assertTrue(node.get("telemetry_export_ok").asBoolean());
        assertEquals(3, node.size());
    }

    @Test
    void anEmptyOutputIsStillWritten() throws Exception {
        JsonNode node = JSON.readTree(EvalProtocol.response("1", "", false));
        assertEquals("", node.get("output").asText());
        assertFalse(node.get("telemetry_export_ok").asBoolean());
    }

    @Test
    void theOtlpMapCannotBeChangedByCallers() {
        Map<String, String> otlp = EvalProtocol.parse("{\"id\":\"1\",\"input\":\"x\",\"otlp\":{\"A\":\"b\"}}").otlp();
        assertThrows(UnsupportedOperationException.class, () -> otlp.put("B", "c"));
    }
}
