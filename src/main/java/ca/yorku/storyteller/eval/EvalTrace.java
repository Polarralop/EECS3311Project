package ca.yorku.storyteller.eval;

import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.api.trace.TracerProvider;
import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import java.time.Duration;
import java.util.Collection;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;

/**
 * Owns the OTLP trace exporter for one evaluation input, using the settings the KUMA runner sends with
 * that input. Adapted from the course template's EvalTrace. When the input has no settings, spans go
 * nowhere and {@link #delivered()} is false.
 *
 * <p>Features: Stage 3 evaluation entry.
 */
final class EvalTrace implements AutoCloseable {

    static final String ENDPOINT = "OTEL_EXPORTER_OTLP_TRACES_ENDPOINT";
    static final String PROTOCOL = "OTEL_EXPORTER_OTLP_TRACES_PROTOCOL";
    static final String HEADERS = "OTEL_EXPORTER_OTLP_TRACES_HEADERS";
    private static final String AUTH_PREFIX = "Authorization=";

    private final CheckedExporter exporter;
    private final SdkTracerProvider provider;

    private EvalTrace(CheckedExporter exporter) {
        this.exporter = exporter;
        this.provider = exporter == null ? null : SdkTracerProvider.builder()
                .setResource(Resource.getDefault().merge(Resource.builder()
                        .put("service.name", "ai-interactive-storyteller").build()))
                .addSpanProcessor(SimpleSpanProcessor.create(exporter))
                .build();
    }

    /**
     * The trace for one input. Empty settings give a trace that records nothing.
     *
     * @throws IllegalStateException if settings are present but are not the course runner's OTLP settings
     */
    static EvalTrace fromSettings(Map<String, String> settings) {
        if (settings == null || settings.isEmpty()) {
            return new EvalTrace(null);
        }
        String authorization = checkSettings(settings);
        SpanExporter delegate = OtlpHttpSpanExporter.builder()
                .setEndpoint(settings.get(ENDPOINT))
                .addHeader("Authorization", authorization)
                .setTimeout(Duration.ofSeconds(3))
                .build();
        return new EvalTrace(new CheckedExporter(delegate));
    }

    /**
     * Checks the runner's settings and returns the Authorization header value.
     *
     * @throws IllegalStateException if the endpoint is missing, the protocol is not http/protobuf or the
     *                               headers are not a bearer Authorization header
     */
    static String checkSettings(Map<String, String> settings) {
        String endpoint = settings.getOrDefault(ENDPOINT, "");
        String protocol = settings.getOrDefault(PROTOCOL, "");
        String headers = settings.getOrDefault(HEADERS, "");
        if (endpoint.isBlank() || !protocol.equals("http/protobuf") || !headers.startsWith(AUTH_PREFIX + "Bearer ")) {
            throw new IllegalStateException("Expected the OTLP settings from the course runner.");
        }
        return headers.substring(AUTH_PREFIX.length());
    }

    Tracer tracer() {
        return provider == null ? TracerProvider.noop().get("storyteller") : provider.get("ca.yorku.storyteller.eval");
    }

    /**
     * Flushes the spans and reports whether every export succeeded. Never throws; false means the
     * evidence for this input may be missing.
     */
    boolean delivered() {
        if (provider == null) {
            return false;
        }
        boolean flushed = provider.forceFlush().join(4, TimeUnit.SECONDS).isSuccess();
        return flushed && !exporter.exports.isEmpty()
                && CompletableResultCode.ofAll(exporter.exports).join(4, TimeUnit.SECONDS).isSuccess();
    }

    @Override
    public void close() {
        if (provider != null) {
            provider.close();
        }
    }

    /** Remembers each export's result so delivery can be confirmed instead of assumed. */
    private static final class CheckedExporter implements SpanExporter {
        private final SpanExporter delegate;
        private final Collection<CompletableResultCode> exports = new ConcurrentLinkedQueue<>();

        CheckedExporter(SpanExporter delegate) {
            this.delegate = delegate;
        }

        @Override
        public CompletableResultCode export(Collection<SpanData> spans) {
            CompletableResultCode result = delegate.export(spans);
            exports.add(result);
            return result;
        }

        @Override
        public CompletableResultCode flush() {
            return delegate.flush();
        }

        @Override
        public CompletableResultCode shutdown() {
            return delegate.shutdown();
        }
    }
}
