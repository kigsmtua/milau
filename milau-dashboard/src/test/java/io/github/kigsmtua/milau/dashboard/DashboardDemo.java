package io.github.kigsmtua.milau.dashboard;

import io.github.kigsmtua.milau.core.client.JobClient;
import io.github.kigsmtua.milau.core.client.JobContext;
import io.github.kigsmtua.milau.core.client.JobHandlerRegistry;
import io.github.kigsmtua.milau.core.client.JobOptions;
import io.github.kigsmtua.milau.core.client.JobRequest;
import io.github.kigsmtua.milau.core.client.JobType;
import io.github.kigsmtua.milau.core.client.RecurringJobClient;
import io.github.kigsmtua.milau.core.job.JobId;
import io.github.kigsmtua.milau.core.recurring.MissedRunPolicy;
import io.github.kigsmtua.milau.core.schedule.Schedule;
import io.github.kigsmtua.milau.core.server.BackgroundJobServer;
import io.github.kigsmtua.milau.core.server.RetryFilter;
import io.github.kigsmtua.milau.core.storage.memory.InMemoryJobStorage;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Runs the dashboard over in-memory storage, with two background job servers and a producer making
 * jobs that succeed, fail, wait and recur: {@code ./gradlew :milau-dashboard:demo}, then open
 * http://localhost:8000. For UI work, also run {@code npm run dev} in {@code src/main/frontend}.
 *
 * <p>Arguments: {@code --port N}, {@code --read-only}, {@code --auth user:password}.
 */
public final class DashboardDemo {

    @JobType("email.send-welcome")
    record SendWelcomeEmail(long userId, String locale) implements JobRequest {
    }

    @JobType("reports.build")
    record BuildReport(String region, int year) implements JobRequest {
    }

    @JobType("payments.reconcile")
    record ReconcilePayments(String batch) implements JobRequest {
    }

    @JobType("images.resize")
    record ResizeImage(String path, int width) implements JobRequest {
    }

    @JobType("customers.import")
    record ImportCustomers(String file, int rows) implements JobRequest {
    }

    private DashboardDemo() {
    }

    public static void main(String[] args) throws InterruptedException {
        int port = MilauDashboard.DEFAULT_PORT;
        boolean readOnly = false;
        String auth = null;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--port" -> port = Integer.parseInt(args[++i]);
                case "--read-only" -> readOnly = true;
                case "--auth" -> auth = args[++i];
                default -> throw new IllegalArgumentException("unknown argument " + args[i]);
            }
        }

        var storage = new InMemoryJobStorage();
        var handlers = JobHandlerRegistry.builder()
                .register(SendWelcomeEmail.class, (request, context) -> {
                    context.logger().debug("Rendering template welcome.{}", request.locale());
                    work(200, 1500);
                    context.logger().info("Sent to user {}", request.userId());
                })
                .register(ImportCustomers.class, DashboardDemo::importCustomers)
                .register(BuildReport.class, (request, context) -> {
                    for (int month = 1; month <= 12; month++) {
                        work(120, 420);
                        context.progress(month, 12);
                    }
                    context.logger().info("Aggregated 12 months of {}", request.region());
                    if (ThreadLocalRandom.current().nextInt(3) == 0) {
                        throw new IllegalStateException("warehouse query for " + request.region() + " timed out after 30s");
                    }
                })
                .register(ReconcilePayments.class, (request, context) -> {
                    work(300, 1200);
                    throw new IllegalArgumentException("batch " + request.batch() + " does not balance",
                            new ArithmeticException("ledger total 10,442.17 != settlement total 10,440.92"));
                })
                .register(ResizeImage.class, (request, context) -> work(50, 400))
                .build();

        var client = new JobClient(storage);
        var recurring = new RecurringJobClient(storage);
        recurring.createOrUpdate("reports.daily", Schedule.cron("0 9 * * MON-FRI", ZoneId.of("Africa/Nairobi")),
                new BuildReport("east-africa", 2026), JobOptions.defaults().withQueue("reports").withName("Daily sales report"));
        recurring.createOrUpdate("inventory.sync", Schedule.every(Duration.ofMinutes(15)), new ResizeImage("/inventory", 0),
                JobOptions.defaults().withName("Sync inventory").withLabels("inventory"), MissedRunPolicy.SKIP);
        recurring.createOrUpdate("images.thumbnails", Schedule.every(Duration.ofMinutes(1)),
                new ResizeImage("/uploads", 320), JobOptions.defaults().withName("Rebuild thumbnails").withLabels("media"));
        recurring.createOrUpdate("payments.nightly", Schedule.cron("30 2 * * *", ZoneId.of("Europe/London")),
                new ReconcilePayments("nightly"), JobOptions.defaults().withQueue("payments").withName("Nightly reconciliation"));

        // Some history to look at from the start.
        for (int i = 0; i < 4; i++) {
            client.schedule(Instant.now().plus(Duration.ofMinutes(5L + i * 30)),
                    new SendWelcomeEmail(9000 + i, "en-GB"), JobOptions.defaults().withQueue("emails").withName("Welcome email, follow-up"));
        }
        JobId cancelled = client.schedule(Instant.now().plus(Duration.ofDays(1)), new BuildReport("west-africa", 2025),
                JobOptions.defaults().withQueue("reports").withName("Annual report"));
        storage.delete(storage.find(cancelled).orElseThrow(), "superseded by the 2026 report");

        var retries = RetryFilter.exponential(Duration.ofSeconds(2), Duration.ofSeconds(20));
        try (var _ = BackgroundJobServer.builder(storage, handlers)
                        .name("web-1 (pid 4121)")
                        .queues("default", "emails")
                        .workerCount(4)
                        .pollInterval(Duration.ofMillis(500))
                        .retryFilter(retries)
                        .build()
                        .start();
                var _ = BackgroundJobServer.builder(storage, handlers)
                        .name("batch-1 (pid 4188)")
                        .queues("reports", "payments", "default")
                        .workerCount(2)
                        .pollInterval(Duration.ofMillis(500))
                        .retryFilter(retries)
                        .build()
                        .start()) {
            var builder = MilauDashboard.builder(storage).port(port).readOnly(readOnly);
            if (auth != null) {
                builder.basicAuth(auth.substring(0, auth.indexOf(':')), auth.substring(auth.indexOf(':') + 1));
            }
            try (var dashboard = builder.build().start()) {
                System.out.println("Milau dashboard demo on " + dashboard.uri() + " (Ctrl-C stops it)");
                produce(client);
            }
        }
    }

    /** Makes a steady, bursty stream of jobs until the JVM stops. */
    private static void produce(JobClient client) throws InterruptedException {
        var random = ThreadLocalRandom.current();
        List<String> locales = List.of("en-GB", "sw-KE", "fr-FR", "de-DE");
        List<String> regions = List.of("east-africa", "west-africa", "europe", "north-america");
        long user = 1000;
        Instant nextImport = Instant.now();
        while (!Thread.currentThread().isInterrupted()) {
            if (!Instant.now().isBefore(nextImport)) {
                client.enqueue(new ImportCustomers("customers-" + random.nextInt(1000) + ".csv", 12_480),
                        JobOptions.defaults().withQueue("emails").withName("Import customers").withLabels("import"));
                nextImport = Instant.now().plus(Duration.ofMinutes(1));
            }
            int burst = random.nextInt(10) == 0 ? 25 : 2;
            for (int i = 0; i < burst; i++) {
                switch (random.nextInt(10)) {
                    case 0, 1, 2, 3 -> client.enqueue(new SendWelcomeEmail(user++, locales.get(random.nextInt(locales.size()))),
                            JobOptions.defaults().withQueue("emails").withName("Welcome email").withLabels("onboarding"));
                    case 4, 5, 6 -> client.enqueue(new ResizeImage("/uploads/" + random.nextInt(100_000) + ".jpg", 1280),
                            JobOptions.defaults().withName("Resize upload").withLabels("media"));
                    case 7, 8 -> client.enqueue(new BuildReport(regions.get(random.nextInt(regions.size())), 2026),
                            JobOptions.defaults().withQueue("reports").withName("Regional report").withLabels("reports", "finance")
                                    .withMaxRetries(1));
                    default -> client.enqueue(new ReconcilePayments("B-" + random.nextInt(10_000)),
                            JobOptions.defaults().withQueue("payments").withName("Reconcile payment batch").withMaxRetries(0));
                }
            }
            Thread.sleep(Duration.ofMillis(900));
        }
    }

    private static void work(int minMillis, int maxMillis) throws InterruptedException {
        Thread.sleep(ThreadLocalRandom.current().nextInt(minMillis, maxMillis));
    }

    /** A long job to watch: it logs and reports progress all the way. */
    private static void importCustomers(ImportCustomers request, JobContext context) throws InterruptedException {
        var log = context.logger();
        log.info("Importing {} rows from {}", request.rows(), request.file());
        int batch = 250;
        for (int done = 0; done < request.rows(); done += batch) {
            work(500, 1100);
            int last = Math.min(done + batch, request.rows());
            log.debug("Saved rows {} to {}", done + 1, last);
            switch (ThreadLocalRandom.current().nextInt(12)) {
                case 0, 1 -> log.warn("Row {}: no phone number, imported without one", done + 17);
                case 2 -> log.error("Row {}: skipped, its e-mail address is taken", done + 42);
                default -> { }
            }
            context.progress(last, request.rows());
        }
        log.info("Imported {}", request.file());
    }
}
