package ca.yorku.storyteller.eval;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The JSON-lines protocol between the KUMA runner (java_session.py) and the evaluation entry: one
 * request object per input line, one response object per output line, with the same id.
 *
 * <p>Request: {@code {"id": "1", "input": "text", "otlp": {"OTEL_EXPORTER_OTLP_TRACES_ENDPOINT": ...}}}.
 * The otlp object is optional here so the entry can also be driven by hand without a trace receiver.
 * <br>Response: {@code {"id": "1", "output": "text", "telemetry_export_ok": true|false}}.
 *
 * <p>Features: Stage 3 evaluation entry.
 */
public final class EvalProtocol {

    private static final ObjectMapper JSON = new ObjectMapper();

    private EvalProtocol() {
    }

    /** One parsed request line. {@code otlp} is empty when the line carries no trace settings. */
    public record Request(String id, String input, Map<String, String> otlp) {
    }

    /**
     * Parses one request line.
     *
     * @throws IllegalArgumentException if the line is not a JSON object, or its id or input is missing or
     *                                  not text, or otlp is present but not an object of text values
     */
    public static Request parse(String line) {
        JsonNode node;
        try {
            node = JSON.readTree(line == null ? "" : line);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("The request line is not valid JSON.");
        }
        if (node == null || !node.isObject()) {
            throw new IllegalArgumentException("The request line must be a JSON object.");
        }
        JsonNode id = node.get("id");
        if (id == null || !id.isTextual() || id.asText().isEmpty()) {
            throw new IllegalArgumentException("The request needs a non-empty text \"id\".");
        }
        JsonNode input = node.get("input");
        if (input == null || !input.isTextual()) {
            throw new IllegalArgumentException("The request needs a text \"input\".");
        }
        Map<String, String> otlp = new LinkedHashMap<>();
        JsonNode settings = node.get("otlp");
        if (settings != null && !settings.isNull()) {
            if (!settings.isObject()) {
                throw new IllegalArgumentException("\"otlp\" must be an object.");
            }
            for (Map.Entry<String, JsonNode> e : settings.properties()) {
                if (!e.getValue().isTextual()) {
                    throw new IllegalArgumentException("otlp setting " + e.getKey() + " must be text.");
                }
                otlp.put(e.getKey(), e.getValue().asText());
            }
        }
        return new Request(id.asText(), input.asText(), Map.copyOf(otlp));
    }

    /** The single-line JSON response for a request. Newlines in the output are escaped by JSON. */
    public static String response(String id, String output, boolean telemetryExported) {
        ObjectNode node = JSON.createObjectNode();
        node.put("id", id);
        node.put("output", output);
        node.put("telemetry_export_ok", telemetryExported);
        try {
            return JSON.writeValueAsString(node);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not write the response JSON.", e);
        }
    }
}
