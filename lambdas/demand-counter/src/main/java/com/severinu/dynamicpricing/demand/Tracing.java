package com.severinu.dynamicpricing.demand;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import io.opentelemetry.context.propagation.ContextPropagators;
import io.opentelemetry.context.propagation.TextMapGetter;
import io.opentelemetry.contrib.awsxray.propagator.AwsXrayLambdaPropagator;
import io.opentelemetry.instrumentation.awssdk.v2_2.AwsSdkTelemetry;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import io.opentelemetry.sdk.trace.samplers.Sampler;
import software.amazon.awssdk.core.interceptor.ExecutionInterceptor;
import software.amazon.distro.opentelemetry.exporter.xray.udp.trace.AwsXrayUdpSpanExporterBuilder;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * OpenTelemetry tracing for this function, exported to AWS X-Ray.
 *
 * <p>With active tracing, Lambda decides per invocation whether it is sampled and passes the X-Ray
 * trace header to the function. One span per invocation continues that trace, and every AWS SDK
 * call inside it becomes a child span, so X-Ray shows each DynamoDB write with its duration.
 * Spans go over UDP to the X-Ray endpoint that Lambda runs next to the function: no collector,
 * no layer, no extra permission beyond writing traces. Unsampled invocations record nothing.
 *
 * <p>A shopper event from a traced API request carries that request's trace context. Counting
 * it gets its own span in the API's trace, so X-Ray shows request, stream and counting as one
 * path; a link points back to the invocation span. The span carries the function name, because
 * X-Ray names the node after it: the API then points at the demand-counter node itself.
 *
 * <p>Without active tracing (tests, a local run) the address is missing and tracing is a no-op.
 */
final class Tracing {

    private static final String XRAY_ADDRESS = "AWS_XRAY_DAEMON_ADDRESS";
    private static final TextMapGetter<Object> NO_HEADERS = new TextMapGetter<>() {
        @Override
        public Iterable<String> keys(Object carrier) {
            return List.of();
        }

        @Override
        public String get(Object carrier, String key) {
            return null;
        }
    };

    private static final TextMapGetter<Map<String, String>> MAP_GETTER = new TextMapGetter<>() {
        @Override
        public Iterable<String> keys(Map<String, String> carrier) {
            return carrier.keySet();
        }

        @Override
        public String get(Map<String, String> carrier, String key) {
            return carrier == null ? null : carrier.get(key);
        }
    };

    private final OpenTelemetry openTelemetry;
    private final Tracer tracer;
    private final String spanName;

    private Tracing(OpenTelemetry openTelemetry, String spanName) {
        this.openTelemetry = openTelemetry;
        this.tracer = openTelemetry.getTracer("com.severinu.dynamicpricing");
        this.spanName = spanName;
    }

    static Tracing fromEnvironment() {
        String functionName = System.getenv().getOrDefault("AWS_LAMBDA_FUNCTION_NAME", "demand-counter");
        String xrayAddress = System.getenv(XRAY_ADDRESS);
        if (xrayAddress == null || xrayAddress.isBlank()) {
            return disabled();
        }
        return exportingTo(new AwsXrayUdpSpanExporterBuilder().build(), functionName);
    }

    static Tracing exportingTo(SpanExporter exporter, String functionName) {
        SdkTracerProvider tracerProvider = SdkTracerProvider.builder()
                .setResource(Resource.getDefault().merge(Resource.create(Attributes.of(
                        AttributeKey.stringKey("service.name"), functionName,
                        AttributeKey.stringKey("cloud.provider"), "aws",
                        AttributeKey.stringKey("cloud.platform"), "aws_lambda"))))
                .setSampler(Sampler.parentBased(Sampler.alwaysOn()))
                .setIdGenerator(new SnapSafeIdGenerator())
                .addSpanProcessor(SimpleSpanProcessor.create(exporter))
                .build();
        OpenTelemetrySdk sdk = OpenTelemetrySdk.builder()
                .setTracerProvider(tracerProvider)
                .setPropagators(ContextPropagators.create(AwsXrayLambdaPropagator.getInstance()))
                .build();
        return new Tracing(sdk, functionName);
    }

    static Tracing disabled() {
        return new Tracing(OpenTelemetry.noop(), "disabled");
    }

    /** Adds a span for every call of the AWS SDK client it is registered with. */
    ExecutionInterceptor awsSdkInterceptor() {
        return AwsSdkTelemetry.create(openTelemetry).createExecutionInterceptor();
    }

    /** Runs one invocation inside a span that continues the trace Lambda started. */
    void invocation(Runnable work) {
        invocation(() -> {
            work.run();
            return null;
        });
    }

    /** Runs one invocation inside a span that continues the trace Lambda started. */
    <T> T invocation(Supplier<T> work) {
        Context parent = openTelemetry.getPropagators().getTextMapPropagator()
                .extract(Context.root(), null, NO_HEADERS);
        Span span = tracer.spanBuilder(spanName).setParent(parent).setSpanKind(SpanKind.SERVER).startSpan();
        try (Scope ignored = span.makeCurrent()) {
            return work.get();
        } catch (RuntimeException e) {
            span.recordException(e);
            span.setStatus(StatusCode.ERROR, e.getClass().getSimpleName());
            throw e;
        } finally {
            span.end();
        }
    }

    /**
     * Runs the counting of one event inside a span of the API request that sent it. Without a
     * valid trace context (request not traced, older record) the work runs without a span.
     */
    <T> T eventFromRequest(String traceparent, Supplier<T> work) {
        if (traceparent == null || traceparent.isBlank()) {
            return work.get();
        }
        Context requestContext = W3CTraceContextPropagator.getInstance()
                .extract(Context.root(), Map.of("traceparent", traceparent), MAP_GETTER);
        if (!Span.fromContext(requestContext).getSpanContext().isValid()) {
            return work.get();
        }
        Span span = tracer.spanBuilder(spanName)
                .setParent(requestContext)
                .addLink(Span.current().getSpanContext())
                .setSpanKind(SpanKind.CONSUMER)
                .setAttribute("messaging.system", "aws_kinesis")
                .startSpan();
        try (Scope ignored = span.makeCurrent()) {
            return work.get();
        } catch (RuntimeException e) {
            span.recordException(e);
            span.setStatus(StatusCode.ERROR, e.getClass().getSimpleName());
            throw e;
        } finally {
            span.end();
        }
    }
}
