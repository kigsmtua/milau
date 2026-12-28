package io.github.kigsmtua.milau.opentelemetry;

import io.github.kigsmtua.milau.core.client.JobClientFilter;
import io.github.kigsmtua.milau.core.client.JobOptions;
import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobConstraints;
import io.github.kigsmtua.milau.core.json.JacksonJsonMapper;
import io.github.kigsmtua.milau.core.json.JsonMapper;
import io.github.kigsmtua.milau.core.lambda.MethodCall;
import io.github.kigsmtua.milau.core.server.JobFilter;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.baggage.propagation.W3CBaggagePropagator;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import io.opentelemetry.context.propagation.TextMapGetter;
import io.opentelemetry.context.propagation.TextMapPropagator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Carries the trace that creates a job over to the server that runs it, and records a span for every
 * run.
 *
 * <pre>{@code
 * MilauTracing tracing = MilauTracing.create(openTelemetry);
 * JobClient jobs = new JobClient(storage).withFilter(tracing);
 * BackgroundJobServer server = BackgroundJobServer.builder(storage, handlers).filter(tracing).build();
 * }</pre>
 *
 * <p><b>Creating a job</b> writes the current trace context to the job's metadata in the W3C format,
 * under {@code traceparent} and {@code tracestate}, whatever propagators the application uses
 * elsewhere, so a server in any language can read it. Metadata the caller set under those keys is
 * left alone. Without a current span no trace is written.
 *
 * <p><b>Running a job</b> starts a {@link SpanKind#CONSUMER} span as a child of that context, or a new
 * trace without one, and makes it current for the handler. Each attempt gets a span of its own, with
 * the same parent. The span is named {@code process} and the job type, or the method for a lambda job,
 * and a failed attempt records the exception and sets the span's status to error.
 *
 * <p>Thread-safe.
 */
public final class MilauTracing implements JobClientFilter, JobFilter {

    /** The instrumentation scope of the spans. */
    public static final String INSTRUMENTATION_NAME = "io.github.kigsmtua.milau";

    private static final TextMapGetter<Map<String, String>> METADATA =
            (metadata, key) -> metadata == null ? null : metadata.get(key);

    /** A job's span and the scope that makes it current. */
    private record Run(Span span, Scope scope) {}

    private final Tracer tracer;
    private final JsonMapper jsonMapper;
    private final TextMapPropagator propagator;

    /** The run on this worker thread; the server calls both hooks on that thread. */
    private final ThreadLocal<Run> current = new ThreadLocal<>();

    private MilauTracing(Tracer tracer, JsonMapper jsonMapper, TextMapPropagator propagator) {
        this.tracer = tracer;
        this.jsonMapper = jsonMapper;
        this.propagator = propagator;
    }

    /**
     * Creates the tracing.
     *
     * @param openTelemetry records the spans
     * @return the filter for clients and servers
     */
    public static MilauTracing create(OpenTelemetry openTelemetry) {
        return create(openTelemetry, new JacksonJsonMapper());
    }

    /**
     * Creates the tracing for an application that does not use {@link JacksonJsonMapper}.
     *
     * @param openTelemetry records the spans
     * @param jsonMapper reads the method of a lambda job, to name its span
     * @return the filter for clients and servers
     */
    public static MilauTracing create(OpenTelemetry openTelemetry, JsonMapper jsonMapper) {
        Objects.requireNonNull(jsonMapper, "jsonMapper");
        return new MilauTracing(
                openTelemetry.getTracer(INSTRUMENTATION_NAME), jsonMapper, W3CTraceContextPropagator.getInstance());
    }

    /**
     * Returns tracing that also carries the OpenTelemetry baggage, under the {@code baggage} metadata
     * key. Baggage may hold personal data, and a job's metadata is stored and shown on the dashboard,
     * so it is off by default.
     *
     * @return the changed tracing
     */
    public MilauTracing withBaggage() {
        return new MilauTracing(tracer, jsonMapper, TextMapPropagator.composite(
                W3CTraceContextPropagator.getInstance(), W3CBaggagePropagator.getInstance()));
    }

    @Override
    public JobOptions beforeCreate(String type, JobOptions options) {
        if (propagator.fields().stream().anyMatch(options.metadata()::containsKey)) {
            return options;
        }
        var metadata = new LinkedHashMap<>(options.metadata());
        propagator.inject(Context.current(), metadata, (carrier, key, value) -> {
            // Tracing must never stop a job from being created, so what does not fit is left out.
            if (carrier.size() < JobConstraints.MAX_METADATA_ENTRIES
                    && value.length() <= JobConstraints.MAX_METADATA_VALUE_LENGTH) {
                carrier.put(key, value);
            }
        });
        return metadata.size() == options.metadata().size() ? options : options.withMetadata(metadata);
    }

    @Override
    public void beforeRun(Job job) {
        Context parent = propagator.extract(Context.root(), job.metadata(), METADATA);
        // The messaging attributes follow OpenTelemetry's semantic conventions for messaging spans.
        Span span = tracer.spanBuilder("process " + operation(job))
                .setParent(parent)
                .setSpanKind(SpanKind.CONSUMER)
                .setAttribute("messaging.system", "milau")
                .setAttribute("messaging.operation.type", "process")
                .setAttribute("messaging.operation.name", "process")
                .setAttribute("messaging.destination.name", job.queue())
                .setAttribute("messaging.message.id", job.id().toString())
                .setAttribute("milau.job.type", job.type())
                .setAttribute("milau.job.name", job.name())
                .setAttribute("milau.job.attempt", job.attempt())
                .startSpan();
        current.set(new Run(span, parent.with(span).makeCurrent()));
    }

    @Override
    public void afterRun(Job job, Throwable failure) {
        Run run = current.get();
        if (run == null) {
            return; // a filter before this one failed the attempt before it was traced
        }
        current.remove();
        run.scope().close();
        if (failure != null) {
            run.span().recordException(failure);
            run.span().setAttribute("error.type", failure.getClass().getName());
            run.span().setStatus(StatusCode.ERROR);
        }
        run.span().end();
    }

    /** What the job runs, with few distinct values: job names may hold ids. */
    private String operation(Job job) {
        if (MethodCall.JOB_TYPE.equals(job.type())) {
            try {
                return MethodCall.fromArgs(job.args(), jsonMapper).displayName();
            } catch (RuntimeException e) {
                return job.type(); // the server reports the bad args when it runs the job
            }
        }
        return job.type();
    }
}
