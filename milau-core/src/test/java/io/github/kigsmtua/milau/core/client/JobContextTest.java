package io.github.kigsmtua.milau.core.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.kigsmtua.milau.core.job.JobId;
import io.github.kigsmtua.milau.core.job.JobLogLevel;
import java.io.Serial;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.Marker;
import org.slf4j.event.Level;
import org.slf4j.helpers.LegacyAbstractLogger;

class JobContextTest {

    private final RecordingOutput output = new RecordingOutput();
    private final JobContext context = new JobContext(
            JobId.newId(), "test.log", "Log", 1, 0, List.of(), Map.of(), output);

    @Test
    void theLoggerWritesFormattedLinesToTheOutput() {
        Logger log = context.logger();

        log.trace("never kept");
        log.debug("a {}", 1);
        log.info("{} of {}", 2, 3);
        log.atWarn().setMessage("w {}").addArgument("x").log();
        log.error("failed on {}", "row 7", new IllegalStateException("boom"));
        log.info(null);

        assertThat(log.isTraceEnabled()).isFalse();
        assertThat(log.getName()).isEqualTo("test.log");
        assertThat(output.lines).hasSize(5);
        assertThat(output.lines.subList(0, 3)).containsExactly("DEBUG a 1", "INFO 2 of 3", "WARN w x");
        assertThat(output.lines.get(3)).startsWith("ERROR failed on row 7" + System.lineSeparator()
                + "java.lang.IllegalStateException: boom").contains("at " + JobContextTest.class.getName());
        assertThat(output.lines.get(4)).isEqualTo("INFO null");
    }

    @Test
    void progressIsChecked() {
        context.progress(3, 10);
        context.progress(12, 10);
        context.progress(45);
        context.progress(0, 0);

        assertThat(output.lines).containsExactly("3/10", "10/10", "45/100", "0/0");
        assertThatThrownBy(() -> context.progress(-1, 10)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> context.progress(101)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aTeeWritesToTheApplicationsLogAndToTheRunningJobs() {
        var application = new ApplicationLogger();
        Logger log = JobLoggers.tee(application);

        log.info("outside a job");
        context.call(() -> {
            log.info("inside {}", "a job");
            log.debug("turned off for both");
            log.warn("with a cause", new IllegalStateException("boom"));
            return null;
        });
        log.info("after the job");

        assertThat(log.getName()).isEqualTo("application");
        assertThat(application.lines).containsExactly(
                "INFO outside a job", "INFO inside {}", "WARN with a cause", "INFO after the job");
        assertThat(output.lines).hasSize(2);
        assertThat(output.lines.getFirst()).isEqualTo("INFO inside a job");
        assertThat(output.lines.getLast()).startsWith("WARN with a cause").contains("IllegalStateException: boom");
    }

    private static final class RecordingOutput implements JobOutput {

        private final List<String> lines = new ArrayList<>();

        @Override
        public void log(JobLogLevel level, String message) {
            lines.add(level + " " + message);
        }

        @Override
        public void progress(long done, long total) {
            lines.add(done + "/" + total);
        }
    }

    /** An application's logger with INFO and above turned on. */
    private static final class ApplicationLogger extends LegacyAbstractLogger {

        @Serial
        private static final long serialVersionUID = 1L;

        private final transient List<String> lines = new ArrayList<>();

        ApplicationLogger() {
            name = "application";
        }

        @Override
        protected void handleNormalizedLoggingCall(
                Level level, Marker marker, String pattern, Object[] arguments, Throwable failure) {
            lines.add(level + " " + pattern);
        }

        @Override
        protected String getFullyQualifiedCallerName() {
            return null;
        }

        @Override
        public boolean isTraceEnabled() {
            return false;
        }

        @Override
        public boolean isDebugEnabled() {
            return false;
        }

        @Override
        public boolean isInfoEnabled() {
            return true;
        }

        @Override
        public boolean isWarnEnabled() {
            return true;
        }

        @Override
        public boolean isErrorEnabled() {
            return true;
        }
    }
}
