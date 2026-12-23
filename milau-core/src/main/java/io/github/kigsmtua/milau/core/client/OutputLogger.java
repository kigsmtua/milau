package io.github.kigsmtua.milau.core.client;

import io.github.kigsmtua.milau.core.job.JobLogLevel;
import java.io.PrintWriter;
import java.io.Serial;
import java.io.StringWriter;
import org.slf4j.Marker;
import org.slf4j.event.Level;
import org.slf4j.helpers.LegacyAbstractLogger;
import org.slf4j.helpers.MessageFormatter;

/** An SLF4J logger that writes to one job's log. Every level but TRACE is on; markers are ignored. */
final class OutputLogger extends LegacyAbstractLogger {

    @Serial
    private static final long serialVersionUID = 1L;

    private final transient JobOutput output;

    OutputLogger(String name, JobOutput output) {
        this.name = name;
        this.output = output;
    }

    /** Formats an SLF4J call and writes it to a job's log; a throwable's stack trace follows the message. */
    static void write(JobOutput output, Level level, String pattern, Object[] arguments, Throwable failure) {
        JobLogLevel jobLevel = switch (level) {
            case ERROR -> JobLogLevel.ERROR;
            case WARN -> JobLogLevel.WARN;
            case INFO -> JobLogLevel.INFO;
            case DEBUG -> JobLogLevel.DEBUG;
            case TRACE -> null;
        };
        if (jobLevel == null) {
            return;
        }
        String message = String.valueOf(MessageFormatter.basicArrayFormat(pattern, arguments));
        if (failure != null) {
            var trace = new StringWriter();
            failure.printStackTrace(new PrintWriter(trace, true));
            message = message + System.lineSeparator() + trace.toString().stripTrailing();
        }
        output.log(jobLevel, message);
    }

    @Override
    protected void handleNormalizedLoggingCall(
            Level level, Marker marker, String pattern, Object[] arguments, Throwable failure) {
        write(output, level, pattern, arguments, failure);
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
        return true;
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
