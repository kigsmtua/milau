package io.github.kigsmtua.milau.core.client;

import java.io.Serial;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.Marker;
import org.slf4j.event.Level;
import org.slf4j.helpers.AbstractLogger;
import org.slf4j.spi.LocationAwareLogger;
import org.slf4j.spi.LoggingEventBuilder;

/**
 * Bridges an application's SLF4J loggers to the logs of the jobs that use them.
 *
 * <pre>{@code
 * private static final Logger log = JobLoggers.tee(LoggerFactory.getLogger(Mailer.class));
 * }</pre>
 *
 * <p>Whatever {@code log} writes goes to the application's log as before. While a job runs on the
 * calling thread, each line also goes to that job's log, where the dashboard shows it.
 */
public final class JobLoggers {

    private JobLoggers() {
    }

    /**
     * Returns a logger that writes to {@code logger} and, when the calling thread runs a job
     * ({@link JobContext#current()}), to the job's log too. The levels {@code logger} has turned on
     * decide what is written to both; TRACE lines never go to a job's log.
     *
     * @param logger the application's logger
     * @return a logger that writes to both; it can be shared and kept in a static field
     */
    public static Logger tee(Logger logger) {
        return new TeeLogger(Objects.requireNonNull(logger, "logger"));
    }

    private static final class TeeLogger extends AbstractLogger {

        @Serial
        private static final long serialVersionUID = 1L;

        /** The class application code calls, so a backend that prints the caller's location finds it. */
        private static final String CALLED_CLASS = AbstractLogger.class.getName();

        private final transient Logger delegate;

        TeeLogger(Logger delegate) {
            this.name = delegate.getName();
            this.delegate = delegate;
        }

        @Override
        protected void handleNormalizedLoggingCall(
                Level level, Marker marker, String pattern, Object[] arguments, Throwable failure) {
            if (delegate instanceof LocationAwareLogger aware) {
                aware.log(marker, CALLED_CLASS, level.toInt(), pattern, arguments, failure);
            } else {
                LoggingEventBuilder event = delegate.makeLoggingEventBuilder(level).setCause(failure);
                if (marker != null) {
                    event = event.addMarker(marker);
                }
                event.log(pattern, arguments == null ? new Object[0] : arguments);
            }
            JobContext.current().ifPresent(
                    job -> OutputLogger.write(job.output(), level, pattern, arguments, failure));
        }

        @Override
        protected String getFullyQualifiedCallerName() {
            return CALLED_CLASS;
        }

        @Override
        public boolean isTraceEnabled() {
            return delegate.isTraceEnabled();
        }

        @Override
        public boolean isTraceEnabled(Marker marker) {
            return delegate.isTraceEnabled(marker);
        }

        @Override
        public boolean isDebugEnabled() {
            return delegate.isDebugEnabled();
        }

        @Override
        public boolean isDebugEnabled(Marker marker) {
            return delegate.isDebugEnabled(marker);
        }

        @Override
        public boolean isInfoEnabled() {
            return delegate.isInfoEnabled();
        }

        @Override
        public boolean isInfoEnabled(Marker marker) {
            return delegate.isInfoEnabled(marker);
        }

        @Override
        public boolean isWarnEnabled() {
            return delegate.isWarnEnabled();
        }

        @Override
        public boolean isWarnEnabled(Marker marker) {
            return delegate.isWarnEnabled(marker);
        }

        @Override
        public boolean isErrorEnabled() {
            return delegate.isErrorEnabled();
        }

        @Override
        public boolean isErrorEnabled(Marker marker) {
            return delegate.isErrorEnabled(marker);
        }
    }
}
