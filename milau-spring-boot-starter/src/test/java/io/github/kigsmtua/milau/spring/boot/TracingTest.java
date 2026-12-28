package io.github.kigsmtua.milau.spring.boot;

import static io.github.kigsmtua.milau.spring.boot.TestServices.await;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.kigsmtua.milau.core.client.JobClient;
import io.github.kigsmtua.milau.opentelemetry.MilauTracing;
import io.github.kigsmtua.milau.spring.boot.TestBeans.Greet;
import io.github.kigsmtua.milau.spring.boot.TestBeans.GreetHandler;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.sdk.testing.junit5.OpenTelemetryExtension;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** One MilauTracing bean, as docs/tracing.md tells applications to define, is enough. */
class TracingTest {

    @RegisterExtension
    static final OpenTelemetryExtension OTEL = OpenTelemetryExtension.create();

    @Test
    void aTracingBeanCoversTheClientAndTheServer() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(MilauAutoConfiguration.class))
                .withUserConfiguration(TracingConfig.class)
                .withPropertyValues("milau.background-job-server.poll-interval=50ms")
                .run(context -> {
                    Span request = OTEL.getOpenTelemetry().getTracer("test").spanBuilder("request").startSpan();
                    try (var _ = request.makeCurrent()) {
                        context.getBean(JobClient.class).enqueue(new Greet("ada"));
                    }
                    request.end();

                    await(() -> OTEL.getSpans().stream().anyMatch(span -> span.getKind() == SpanKind.CONSUMER
                            && span.getParentSpanId().equals(request.getSpanContext().getSpanId())));
                    assertThat(context).hasSingleBean(MilauTracing.class);
                });
    }

    @Configuration(proxyBeanMethods = false)
    static class TracingConfig {
        @Bean
        MilauTracing milauTracing() {
            return MilauTracing.create(OTEL.getOpenTelemetry());
        }

        @Bean
        GreetHandler greetHandler() {
            return new GreetHandler();
        }
    }
}
