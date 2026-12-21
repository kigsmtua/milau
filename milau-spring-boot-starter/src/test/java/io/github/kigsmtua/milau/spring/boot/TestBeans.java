package io.github.kigsmtua.milau.spring.boot;

import io.github.kigsmtua.milau.core.client.JobContext;
import io.github.kigsmtua.milau.core.client.JobHandler;
import io.github.kigsmtua.milau.core.client.JobRequest;
import io.github.kigsmtua.milau.core.client.JobType;
import io.github.kigsmtua.milau.core.client.Recurring;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;

/** Jobs, handlers and services the starter tests register as beans. */
final class TestBeans {

    private TestBeans() {
    }

    @JobType("test.greet")
    record Greet(String name) implements JobRequest {}

    /** Records whom it greeted. */
    static final class GreetHandler implements JobHandler<Greet> {
        final BlockingQueue<String> greeted = new LinkedBlockingQueue<>();

        @Override
        public void handle(Greet request, JobContext context) {
            greeted.add(request.name());
        }
    }

    @JobType("test.tick")
    record Tick() implements JobRequest {}

    /** A recurring handler; not final, so it can be proxied with CGLIB. */
    @Recurring(id = "test.ticks", interval = "PT1H", queue = "default")
    static class TickHandler implements JobHandler<Tick> {
        final AtomicInteger ticks = new AtomicInteger();

        @Override
        public void handle(Tick request, JobContext context) {
            ticks.incrementAndGet();
        }
    }

    /** A service lambda jobs call. */
    public static class Mailer {
        final BlockingQueue<String> sent = new LinkedBlockingQueue<>();

        public void send(String to) {
            sent.add(to);
        }
    }

    /** A service with a recurring method. */
    public static class Reports {
        final AtomicInteger rebuilds = new AtomicInteger();

        @Recurring(id = "test.reports.rebuild", cron = "0 3 * * *", zone = "Africa/Nairobi")
        public void rebuild() {
            rebuilds.incrementAndGet();
        }
    }

    /** A service type a factory method can declare instead of its implementation's class. */
    public interface ReportService {
    }

    /** An implementation whose recurring method its declared type does not show. */
    public static class ReportsImpl implements ReportService {
        final AtomicInteger rebuilds = new AtomicInteger();

        @Recurring(id = "test.reports-impl.rebuild", interval = "PT1H")
        public void rebuild() {
            rebuilds.incrementAndGet();
        }
    }

    /** A service type that declares the recurring method its implementation annotates. */
    public interface Rebuilder {
        void rebuild();
    }

    /** An implementation a JDK proxy of {@link Rebuilder} wraps. */
    public static class RebuilderImpl implements Rebuilder {
        final AtomicInteger rebuilds = new AtomicInteger();

        @Override
        @Recurring(id = "test.rebuilder.rebuild", interval = "PT1H")
        public void rebuild() {
            rebuilds.incrementAndGet();
        }
    }

    /** {@link Recurring} on a class that is not a handler: a mistake. */
    @Recurring(id = "test.not-a-handler", interval = "PT1H")
    public static class NotAHandler {
    }

    /** {@link Recurring} on a method with a parameter: a mistake. */
    public static class RecurringWithParameter {
        @Recurring(id = "test.with-parameter", interval = "PT1H")
        public void run(String name) {
        }
    }
}
