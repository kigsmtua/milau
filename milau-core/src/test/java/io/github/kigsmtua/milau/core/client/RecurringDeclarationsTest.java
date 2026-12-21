package io.github.kigsmtua.milau.core.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.kigsmtua.milau.core.json.JacksonJsonMapper;
import io.github.kigsmtua.milau.core.lambda.MethodCall;
import io.github.kigsmtua.milau.core.recurring.MissedRunPolicy;
import io.github.kigsmtua.milau.core.recurring.RecurringJobDefinition;
import io.github.kigsmtua.milau.core.schedule.Schedule;
import java.lang.reflect.Method;
import java.time.Duration;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;

class RecurringDeclarationsTest {

    private final JacksonJsonMapper json = new JacksonJsonMapper();

    @JobType("report.nightly")
    record NightlyReport() implements JobRequest {}

    @Recurring(id = "reports.nightly", cron = "0 2 * * *", zone = "Africa/Nairobi", queue = "reports",
            missedRunPolicy = MissedRunPolicy.SKIP)
    static final class NightlyReportHandler implements JobHandler<NightlyReport> {
        @Override
        public void handle(NightlyReport request, JobContext context) {
        }
    }

    static class Reports {
        @Recurring(id = "reports.rebuild", interval = "PT15M")
        public void rebuildAll() {
        }

        @Recurring(id = "reports.static", cron = "@daily")
        public static void cleanUp() {
        }

        public void notRecurring() {
        }

        @Recurring(id = "reports.with-args", interval = "PT1M")
        public void withArgs(String name) {
        }

        @Recurring(id = "reports.both", cron = "@daily", interval = "PT1M")
        public void both() {
        }

        @Recurring(id = "reports.bad-zone", cron = "@daily", zone = "Mars/Olympus")
        public void badZone() {
        }
    }

    static final class SpecialReports extends Reports {
    }

    interface Rebuilder {
        void rebuild();
    }

    static final class RebuilderImpl implements Rebuilder {
        @Override
        @Recurring(id = "rebuilder.rebuild", interval = "PT1H")
        public void rebuild() {
        }
    }

    @Test
    void readsAnAnnotatedHandlerClass() {
        RecurringJobDefinition definition =
                RecurringDeclarations.ofHandler(NightlyReportHandler.class, "report.nightly").orElseThrow();

        assertThat(definition.id()).isEqualTo("reports.nightly");
        assertThat(definition.schedule()).isEqualTo(Schedule.cron("0 2 * * *", ZoneId.of("Africa/Nairobi")));
        assertThat(definition.type()).isEqualTo("report.nightly");
        assertThat(definition.name()).isEqualTo("report.nightly");
        assertThat(definition.queue()).isEqualTo("reports");
        assertThat(definition.args()).isEqualTo("{}");
        assertThat(definition.missedRunPolicy()).isEqualTo(MissedRunPolicy.SKIP);
    }

    @Test
    void aClassWithoutTheAnnotationDeclaresNothing() {
        assertThat(RecurringDeclarations.ofHandler(String.class, "report.nightly")).isEmpty();
    }

    @Test
    void readsAnAnnotatedMethodAsALambdaJobThatCallsIt() throws NoSuchMethodException {
        RecurringJobDefinition definition = RecurringDeclarations.ofMethod(Reports.class,
                Reports.class.getMethod("rebuildAll"), json).orElseThrow();

        assertThat(definition.id()).isEqualTo("reports.rebuild");
        assertThat(definition.schedule()).isEqualTo(Schedule.every(Duration.ofMinutes(15)));
        assertThat(definition.type()).isEqualTo(MethodCall.JOB_TYPE);
        assertThat(definition.name()).isEqualTo("RecurringDeclarationsTest$Reports.rebuildAll");
        assertThat(definition.queue()).isEqualTo("default");
        assertThat(definition.missedRunPolicy()).isEqualTo(MissedRunPolicy.RUN_ONCE);
        MethodCall call = MethodCall.fromArgs(definition.args(), json);
        assertThat(call.handler()).isEqualTo(Reports.class.getName() + "#rebuildAll()");
        assertThat(call.arguments()).isEmpty();
    }

    @Test
    void anInheritedMethodIsCalledThroughTheOwner() throws NoSuchMethodException {
        RecurringJobDefinition definition = RecurringDeclarations.ofMethod(SpecialReports.class,
                SpecialReports.class.getMethod("rebuildAll"), json).orElseThrow();

        assertThat(MethodCall.fromArgs(definition.args(), json).className()).isEqualTo(SpecialReports.class.getName());
    }

    @Test
    void aMethodCanBeCalledThroughAnInterfaceItImplements() throws NoSuchMethodException {
        RecurringJobDefinition definition = RecurringDeclarations.ofMethod(Rebuilder.class,
                RebuilderImpl.class.getMethod("rebuild"), json).orElseThrow();

        assertThat(definition.id()).isEqualTo("rebuilder.rebuild");
        assertThat(MethodCall.fromArgs(definition.args(), json).handler())
                .isEqualTo(Rebuilder.class.getName() + "#rebuild()");
    }

    @Test
    void aStaticMethodCanRecur() throws NoSuchMethodException {
        assertThat(RecurringDeclarations.ofMethod(Reports.class, Reports.class.getMethod("cleanUp"), json))
                .map(RecurringJobDefinition::id)
                .contains("reports.static");
    }

    @Test
    void aMethodWithoutTheAnnotationDeclaresNothing() throws NoSuchMethodException {
        assertThat(RecurringDeclarations.ofMethod(Reports.class, Reports.class.getMethod("notRecurring"), json))
                .isEmpty();
    }

    @Test
    void rejectsInvalidMethods() throws NoSuchMethodException {
        Method withArgs = Reports.class.getMethod("withArgs", String.class);
        assertThatThrownBy(() -> RecurringDeclarations.ofMethod(Reports.class, withArgs, json))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Reports#withArgs")
                .hasMessageContaining("takes no parameters");

        Method rebuild = Reports.class.getMethod("rebuildAll");
        assertThatThrownBy(() -> RecurringDeclarations.ofMethod(String.class, rebuild, json))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("neither is a subtype");

        Method unrelated = Reports.class.getMethod("rebuildAll");
        assertThatThrownBy(() -> RecurringDeclarations.ofMethod(Rebuilder.class, unrelated, json))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("nor has a public method it implements");

        Method both = Reports.class.getMethod("both");
        assertThatThrownBy(() -> RecurringDeclarations.ofMethod(Reports.class, both, json))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("needs exactly one of cron and interval");

        Method badZone = Reports.class.getMethod("badZone");
        assertThatThrownBy(() -> RecurringDeclarations.ofMethod(Reports.class, badZone, json))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Reports#badZone is invalid");
    }
}
