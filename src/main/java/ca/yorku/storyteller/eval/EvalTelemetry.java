package ca.yorku.storyteller.eval;

import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.api.trace.TracerProvider;

/**
 * Holds the tracer of the input being answered, so the long-lived tracing decorators record each
 * input's model and tool calls into that input's trace. Between inputs it holds a no-op tracer.
 *
 * <p>Features: Stage 3 evaluation entry.
 */
final class EvalTelemetry {

    private static final Tracer NOOP = TracerProvider.noop().get("storyteller");

    private volatile Tracer current = NOOP;

    Tracer tracer() {
        return current;
    }

    void use(Tracer tracer) {
        current = tracer == null ? NOOP : tracer;
    }

    void reset() {
        current = NOOP;
    }
}
