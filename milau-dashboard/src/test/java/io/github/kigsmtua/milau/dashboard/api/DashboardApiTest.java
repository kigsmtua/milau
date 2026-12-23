package io.github.kigsmtua.milau.dashboard.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobFailure;
import io.github.kigsmtua.milau.core.job.JobId;
import io.github.kigsmtua.milau.core.job.JobLogLevel;
import io.github.kigsmtua.milau.core.job.JobLogLine;
import io.github.kigsmtua.milau.core.job.JobProgress;
import io.github.kigsmtua.milau.core.job.JobState;
import io.github.kigsmtua.milau.core.json.JacksonJsonMapper;
import io.github.kigsmtua.milau.core.recurring.MissedRunPolicy;
import io.github.kigsmtua.milau.core.recurring.RecurringJobDefinition;
import io.github.kigsmtua.milau.core.schedule.Schedule;
import io.github.kigsmtua.milau.core.storage.ClaimRequest;
import io.github.kigsmtua.milau.core.storage.JobStorage;
import io.github.kigsmtua.milau.core.storage.ServerInfo;
import io.github.kigsmtua.milau.core.storage.memory.InMemoryJobStorage;
import io.github.kigsmtua.milau.dashboard.api.DashboardApiException.Reason;
import io.github.kigsmtua.milau.testing.MutableClock;
import io.github.kigsmtua.milau.testing.TestJobs;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class DashboardApiTest {

    private static final Instant START = Instant.parse("2026-12-01T09:00:00Z");

    private final MutableClock clock = new MutableClock(START);
    private final InMemoryJobStorage storage = new InMemoryJobStorage(clock);
    private final DashboardApi api = new DashboardApi(storage, new JacksonJsonMapper(), clock, false);

    // ------------------------------------------------------------------ reading

    @Test
    void infoSaysWhatTheClientCanDo() {
        assertThat(api.info("alice")).isEqualTo(new DashboardInfo("v1", false, true, "alice"));
        assertThat(readOnlyApi().info(null)).isEqualTo(new DashboardInfo("v1", true, true, null));
    }

    @Test
    void overviewCountsJobsInEveryStateAndTheServersAndRecurringJobs() {
        enqueue(3);
        Job failed = failed();
        storage.create(TestJobs.scheduled("default", clock, START.plusSeconds(3600)));
        storage.heartbeat(new ServerInfo("server-1", "host-1", List.of("default"), 4));
        storage.saveRecurringJob(recurring("reports.daily"));

        Overview overview = api.overview();

        assertThat(overview.jobs()).containsExactly(
                Map.entry("SCHEDULED", 1L),
                Map.entry("ENQUEUED", 3L),
                Map.entry("PROCESSING", 0L),
                Map.entry("SUCCEEDED", 0L),
                Map.entry("FAILED", 1L),
                Map.entry("DELETED", 0L));
        assertThat(overview.servers()).isEqualTo(1);
        assertThat(overview.recurringJobs()).isEqualTo(1L);
        assertThat(overview.at()).isEqualTo(clock.instant().toString());
        assertThat(failed.state()).isEqualTo(JobState.FAILED);
    }

    @Test
    void overviewOfAStorageWithoutRecurringJobsHasNoRecurringCount() {
        var plain = new DashboardApi(jobStorageOnly(storage), new JacksonJsonMapper(), clock, false);

        assertThat(plain.overview().recurringJobs()).isNull();
        assertThat(plain.info(null).recurringJobs()).isFalse();
        assertThatThrownBy(() -> plain.recurringJobs(0, 10))
                .isInstanceOfSatisfying(DashboardApiException.class, e -> assertThat(e.reason()).isEqualTo(Reason.NOT_FOUND));
    }

    @Test
    void jobsAreListedNewestFirstPageByPage() {
        List<Job> jobs = enqueue(5);

        JobPage first = api.jobs(JobState.ENQUEUED, 0, 2, DashboardApi.Order.NEWEST);
        JobPage second = api.jobs(JobState.ENQUEUED, 2, 2, DashboardApi.Order.NEWEST);
        JobPage last = api.jobs(JobState.ENQUEUED, 4, 2, DashboardApi.Order.NEWEST);
        JobPage beyond = api.jobs(JobState.ENQUEUED, 6, 2, DashboardApi.Order.NEWEST);

        assertThat(ids(first)).containsExactly(id(jobs, 4), id(jobs, 3));
        assertThat(ids(second)).containsExactly(id(jobs, 2), id(jobs, 1));
        assertThat(ids(last)).containsExactly(id(jobs, 0));
        assertThat(beyond.items()).isEmpty();
        assertThat(List.of(first.total(), second.total(), last.total(), beyond.total())).containsOnly(5L);
        assertThat(first.order()).isEqualTo("newest");
        assertThat(first.state()).isEqualTo("ENQUEUED");
    }

    @Test
    void aNewestPageIsReadAgainWhenJobsLeaveTheStateBetweenReads() {
        List<Job> jobs = enqueue(10);
        // Two of the oldest jobs are claimed right after the API counts the ENQUEUED jobs.
        var reads = new int[1];
        JobStorage busy = (JobStorage) Proxy.newProxyInstance(JobStorage.class.getClassLoader(),
                new Class<?>[] {JobStorage.class}, (_, method, args) -> {
                    Object result = invoke(storage, method, args);
                    if (method.getName().equals("findByState") && reads[0]++ == 0) {
                        storage.claim(new ClaimRequest("default", "worker-1", 2, Duration.ofMinutes(5)));
                    }
                    return result;
                });

        JobPage page = new DashboardApi(busy, new JacksonJsonMapper(), clock, false)
                .jobs(JobState.ENQUEUED, 0, 3, DashboardApi.Order.NEWEST);

        assertThat(ids(page)).containsExactly(id(jobs, 9), id(jobs, 8), id(jobs, 7));
        assertThat(page.total()).isEqualTo(8);
    }

    @Test
    void jobsCanBeListedOldestFirst() {
        List<Job> jobs = enqueue(3);

        JobPage page = api.jobs(JobState.ENQUEUED, 1, 5, DashboardApi.Order.OLDEST);

        assertThat(ids(page)).containsExactly(id(jobs, 1), id(jobs, 2));
        assertThat(page.order()).isEqualTo("oldest");
        assertThat(page.total()).isEqualTo(3);
    }

    @Test
    void aPageOutOfRangeIsABadRequest() {
        assertRefused(() -> api.jobs(JobState.ENQUEUED, -1, 10, DashboardApi.Order.NEWEST), Reason.BAD_REQUEST);
        assertRefused(() -> api.jobs(JobState.ENQUEUED, 0, 0, DashboardApi.Order.NEWEST), Reason.BAD_REQUEST);
        assertRefused(() -> api.jobs(JobState.ENQUEUED, 0, 1001, DashboardApi.Order.NEWEST), Reason.BAD_REQUEST);
        assertRefused(() -> api.recurringJobs(0, 0), Reason.BAD_REQUEST);
    }

    @Test
    void aListedJobShowsWhatItsStateIsAbout() {
        Job failed = failed();
        Job scheduled = storage.create(TestJobs.scheduled("mail", clock, START.plusSeconds(60)));
        Job processing = claimOne();

        JobSummary failedSummary = api.jobs(JobState.FAILED, 0, 10, DashboardApi.Order.NEWEST).items().getFirst();
        JobSummary scheduledSummary = api.jobs(JobState.SCHEDULED, 0, 10, DashboardApi.Order.NEWEST).items().getFirst();
        JobSummary processingSummary = api.jobs(JobState.PROCESSING, 0, 10, DashboardApi.Order.NEWEST).items().getFirst();

        assertThat(failedSummary.id()).isEqualTo(failed.id().toString());
        assertThat(failedSummary.failure()).isEqualTo(new FailureView("java.io.IOException", "disk full", null));
        assertThat(failedSummary.name()).isEqualTo("test job");
        assertThat(failedSummary.labels()).containsExactly("test");
        assertThat(failedSummary.attempt()).isEqualTo(1);
        assertThat(scheduledSummary.id()).isEqualTo(scheduled.id().toString());
        assertThat(scheduledSummary.scheduledAt()).isEqualTo(START.plusSeconds(60).toString());
        assertThat(scheduledSummary.queue()).isEqualTo("mail");
        assertThat(processingSummary.id()).isEqualTo(processing.id().toString());
        assertThat(processingSummary.owner()).isEqualTo("worker-1");
    }

    @Test
    void jobDetailHasTheArgsMetadataHistoryAndFailureDetails() {
        Job failed = failed();

        JobDetail detail = api.job(failed.id().toString());

        assertThat(detail.job().state()).isEqualTo("FAILED");
        assertThat(detail.args()).isEqualTo(Map.of("answer", 42));
        assertThat(detail.metadata()).containsEntry("origin", "milau-test-fixtures");
        assertThat(detail.version()).isEqualTo(failed.version());
        assertThat(detail.leaseExpiresAt()).isNull();
        assertThat(detail.history()).extracting(HistoryEntry::state).containsExactly("ENQUEUED", "PROCESSING", "FAILED");
        assertThat(detail.history().get(0).reason()).isEqualTo("created");
        assertThat(detail.history().get(1).owner()).isEqualTo("worker-1");
        assertThat(detail.history().get(1).attempt()).isEqualTo(1);
        assertThat(detail.history().get(2).failure().type()).isEqualTo("java.io.IOException");
        assertThat(detail.history().get(2).failure().details()).contains("disk full");
        assertThat(detail.canRequeue()).isTrue();
        assertThat(detail.canDelete()).isTrue();
    }

    @Test
    void aProcessingJobShowsItsLease() {
        Job processing = claimOne();

        JobDetail detail = api.job(processing.id().toString());

        assertThat(detail.leaseExpiresAt()).isEqualTo(START.plus(Duration.ofMinutes(5)).toString());
        assertThat(detail.canRequeue()).isFalse();
        assertThat(detail.canDelete()).isTrue();
    }

    @Test
    void aRetriedJobHasNoProgressUntilItsNewRunReports() {
        Job job = claimOne();
        assertProgress(job, null);
        storage.saveProgress(job.id(), new JobProgress(job.run(), 2, 3, START));
        ProgressView reported = new ProgressView(2, 3, 66, START.toString());
        assertProgress(job, reported);

        Job failed = storage.fail(job, JobFailure.of(new IOException("disk full")));
        assertProgress(job, reported);
        Job scheduled = storage.reschedule(failed, START.plusSeconds(60), "retry");
        assertProgress(job, null);
        storage.enqueue(scheduled, "run now");
        assertProgress(job, null);

        Job retried = reclaim(job);
        assertThat(retried.attempt()).isEqualTo(2);
        assertProgress(job, null);
        storage.saveProgress(job.id(), new JobProgress(retried.run(), 1, 1, START));
        assertProgress(job, new ProgressView(1, 1, 100, START.toString()));
    }

    @Test
    void aRequeuedSucceededJobHasNoProgress() {
        Job job = claimOne();
        storage.saveProgress(job.id(), new JobProgress(job.run(), 3, 3, START));
        storage.complete(job);
        assertProgress(job, new ProgressView(3, 3, 100, START.toString()));

        api.requeue(job.id().toString(), null);

        assertProgress(job, null);
    }

    @Test
    void aReleasedJobHasNoProgressUntilItsNewRunReports() {
        Job job = claimOne();
        storage.saveProgress(job.id(), new JobProgress(job.run(), 8, 10, START));
        storage.release(job, "server stopped");
        assertProgress(job, null);

        Job restarted = reclaim(job);
        assertThat(restarted.attempt()).isEqualTo(job.attempt());
        assertProgress(job, null);
        storage.saveProgress(job.id(), new JobProgress(job.run(), 9, 10, START));
        assertProgress(job, null);
        storage.saveProgress(job.id(), new JobProgress(restarted.run(), 1, 10, START));
        assertProgress(job, new ProgressView(1, 10, 10, START.toString()));
    }

    private Job reclaim(Job job) {
        return storage.claim(new ClaimRequest(job.queue(), "worker-2", 1, Duration.ofMinutes(5))).getFirst();
    }

    /** Checks the progress in both the job's detail and its live update. */
    private void assertProgress(Job job, ProgressView expected) {
        String id = job.id().toString();
        assertThat(api.job(id).progress()).isEqualTo(expected);
        assertThat(api.jobUpdate(id, 0).orElseThrow().progress()).isEqualTo(expected);
    }

    @Test
    void aJobsLogIsReadFromAnyLineOn() {
        Job job = enqueue(1).getFirst();
        String id = job.id().toString();
        assertThat(api.log(id, 0, 1000)).isEqualTo(new JobLog(id, List.of()));
        storage.appendLog(job.id(), List.of(
                JobLogLine.of(1, START, JobLogLevel.INFO, "one"), JobLogLine.of(1, START, JobLogLevel.WARN, "two")));

        assertThat(api.log(id, 1, 1000).lines())
                .containsExactly(new LogLineView(2, 1, START.toString(), "WARN", "two"));
        assertThat(api.log(id, 0, 1).lines()).extracting(LogLineView::message).containsExactly("one");
        assertRefused(() -> api.log(id, -1, 10), Reason.BAD_REQUEST);
        assertRefused(() -> api.log(id, 0, 1001), Reason.BAD_REQUEST);
        assertRefused(() -> api.log("nope", 0, 10), Reason.BAD_REQUEST);
        assertRefused(() -> api.log(JobId.newId(clock).toString(), 0, 10), Reason.NOT_FOUND);
    }

    @Test
    void anUnknownOrMalformedJobIdIsRefused() {
        assertRefused(() -> api.job(JobId.newId(clock).toString()), Reason.NOT_FOUND);
        assertRefused(() -> api.job("not-a-uuid"), Reason.BAD_REQUEST);
        assertRefused(() -> api.job("6f1c2a3e-1b2c-4d5e-8f90-123456789abc"), Reason.BAD_REQUEST);
    }

    // ------------------------------------------------------------------ changing jobs

    @Test
    void requeueingAFailedJobRetriesItAndRecordsWhoDidIt() {
        Job failed = failed();

        JobDetail detail = api.requeue(failed.id().toString(), "alice");

        assertThat(detail.job().state()).isEqualTo("ENQUEUED");
        assertThat(detail.history().getLast().reason()).isEqualTo("requeued from the dashboard by alice");
        assertThat(storage.find(failed.id()).orElseThrow().state()).isEqualTo(JobState.ENQUEUED);
    }

    @Test
    void requeueingAScheduledJobRunsItNow() {
        Job scheduled = storage.create(TestJobs.scheduled("default", clock, START.plusSeconds(3600)));

        JobDetail detail = api.requeue(scheduled.id().toString(), null);

        assertThat(detail.job().state()).isEqualTo("ENQUEUED");
        assertThat(detail.history().getLast().reason()).isEqualTo("requeued from the dashboard");
    }

    @Test
    void anEnqueuedOrProcessingJobCannotBeRequeued() {
        Job enqueued = enqueue(1).getFirst();
        Job processing = claimOne();

        assertThatThrownBy(() -> api.requeue(enqueued.id().toString(), null))
                .isInstanceOf(DashboardApiException.class)
                .hasMessage("job " + enqueued.id() + " is already ENQUEUED");
        assertThatThrownBy(() -> api.requeue(processing.id().toString(), null))
                .isInstanceOf(DashboardApiException.class)
                .hasMessageContaining("is PROCESSING; delete it to stop it");
        assertThat(storage.find(processing.id()).orElseThrow().state()).isEqualTo(JobState.PROCESSING);
    }

    @Test
    void deletingAJobKeepsItRestorable() {
        Job processing = claimOne();

        JobDetail deleted = api.delete(processing.id().toString(), "bob");
        JobDetail restored = api.requeue(processing.id().toString(), "bob");

        assertThat(deleted.job().state()).isEqualTo("DELETED");
        assertThat(deleted.history().getLast().reason()).isEqualTo("deleted from the dashboard by bob");
        assertThat(deleted.canDelete()).isFalse();
        assertThat(deleted.canRequeue()).isTrue();
        assertThat(restored.job().state()).isEqualTo("ENQUEUED");
        api.delete(processing.id().toString(), null);
        assertRefused(() -> api.delete(processing.id().toString(), null), Reason.CONFLICT);
    }

    @Test
    void aChangeIsRetriedWhenTheJobChangesUnderIt() {
        Job failed = failed();
        // Each find hands back the version read before another writer moved the job on, once.
        var racing = new RacingStorage(storage, failed.id());

        JobDetail detail = new DashboardApi(racing.proxy(), new JacksonJsonMapper(), clock, false)
                .requeue(failed.id().toString(), null);

        assertThat(detail.job().state()).isEqualTo("ENQUEUED");
        assertThat(racing.staleReads).isEqualTo(1);
    }

    @Test
    void bulkActionsReportEveryJob() {
        Job failed = failed();
        Job enqueued = enqueue(1).getFirst();
        String unknown = JobId.newId(clock).toString();

        BulkResult result = api.requeueAll(List.of(failed.id().toString(), enqueued.id().toString(), unknown, "junk"), "carol");

        assertThat(result.changed()).isEqualTo(1);
        assertThat(result.refused()).isEqualTo(3);
        assertThat(result.results()).containsExactly(
                new ActionResult(failed.id().toString(), true, "ENQUEUED", null),
                new ActionResult(enqueued.id().toString(), false, "ENQUEUED", "job " + enqueued.id() + " is already ENQUEUED"),
                new ActionResult(unknown, false, null, "no job " + unknown),
                new ActionResult("junk", false, null, "not a job id: junk"));

        BulkResult deleted = api.deleteAll(List.of(failed.id().toString(), enqueued.id().toString()), null);
        assertThat(deleted.changed()).isEqualTo(2);
        assertThat(api.overview().jobs()).containsEntry("DELETED", 2L);
    }

    @Test
    void aBulkActionNeedsOneToAThousandIds() {
        assertRefused(() -> api.deleteAll(List.of(), null), Reason.BAD_REQUEST);
        List<String> tooMany = IntStream.range(0, 1001).mapToObj(i -> JobId.newId(clock).toString()).toList();
        assertRefused(() -> api.deleteAll(tooMany, null), Reason.BAD_REQUEST);
    }

    @Test
    void aReadOnlyApiRefusesEveryChange() {
        Job failed = failed();
        storage.saveRecurringJob(recurring("reports.daily"));
        DashboardApi readOnly = readOnlyApi();
        String id = failed.id().toString();

        assertRefused(() -> readOnly.requeue(id, null), Reason.READ_ONLY);
        assertRefused(() -> readOnly.delete(id, null), Reason.READ_ONLY);
        assertRefused(() -> readOnly.requeueAll(List.of(id), null), Reason.READ_ONLY);
        assertRefused(() -> readOnly.deleteAll(List.of(id), null), Reason.READ_ONLY);
        assertRefused(() -> readOnly.trigger("reports.daily"), Reason.READ_ONLY);
        assertRefused(() -> readOnly.deleteRecurringJob("reports.daily"), Reason.READ_ONLY);
        assertThat(readOnly.job(id).canRequeue()).isFalse();
        assertThat(readOnly.job(id).canDelete()).isFalse();
        assertThat(storage.find(failed.id()).orElseThrow().state()).isEqualTo(JobState.FAILED);
        assertThat(storage.findRecurringJob("reports.daily")).isPresent();
    }

    // ------------------------------------------------------------------ recurring jobs and servers

    @Test
    void recurringJobsAreListedById() {
        storage.saveRecurringJob(recurring("b.interval"));
        storage.saveRecurringJob(new RecurringJobDefinition("a.cron",
                Schedule.cron("0 9 * * MON-FRI", ZoneId.of("Africa/Nairobi")), "reports.build", "reports",
                "Daily report", "{\"region\":\"east\"}", List.of("reports"), Map.of(), 2, MissedRunPolicy.SKIP));

        RecurringJobPage page = api.recurringJobs(0, 10);

        assertThat(page.total()).isEqualTo(2);
        assertThat(page.items()).extracting(RecurringJobView::id).containsExactly("a.cron", "b.interval");
        RecurringJobView cron = page.items().getFirst();
        assertThat(cron.scheduleKind()).isEqualTo("cron");
        assertThat(cron.schedule()).isEqualTo("0 9 * * MON-FRI");
        assertThat(cron.zone()).isEqualTo("Africa/Nairobi");
        assertThat(cron.missedRunPolicy()).isEqualTo("SKIP");
        assertThat(cron.args()).isEqualTo(Map.of("region", "east"));
        // 09:00 in Nairobi (UTC+3) on the next weekday after Tuesday 2026-12-01 12:00 local.
        assertThat(cron.nextRunAt()).isEqualTo("2026-12-02T06:00:00Z");
        assertThat(page.items().getLast().nextRunAt()).isEqualTo("2026-12-01T09:15:00Z");
        RecurringJobView interval = page.items().getLast();
        assertThat(interval.scheduleKind()).isEqualTo("interval");
        assertThat(interval.schedule()).isEqualTo("PT15M");
        assertThat(interval.zone()).isNull();
        assertThat(api.recurringJob("b.interval")).isEqualTo(interval);
        assertThat(api.recurringJobs(1, 10).items()).extracting(RecurringJobView::id).containsExactly("b.interval");
    }

    @Test
    void triggeringARecurringJobEnqueuesARunNow() {
        storage.saveRecurringJob(recurring("reports.daily"));

        TriggeredRun run = api.trigger("reports.daily");

        Job job = storage.find(JobId.parse(run.jobId())).orElseThrow();
        assertThat(job.state()).isEqualTo(JobState.ENQUEUED);
        assertThat(job.metadata()).containsEntry(RecurringJobDefinition.RECURRING_JOB_ID_METADATA, "reports.daily");
        assertThat(api.job(run.jobId()).job().recurringJobId()).isEqualTo("reports.daily");
        assertRefused(() -> api.trigger("missing"), Reason.NOT_FOUND);
    }

    @Test
    void deletingARecurringJobStopsItsRuns() {
        storage.saveRecurringJob(recurring("reports.daily"));

        api.deleteRecurringJob("reports.daily");

        assertThat(storage.findRecurringJob("reports.daily")).isEmpty();
        assertRefused(() -> api.deleteRecurringJob("reports.daily"), Reason.NOT_FOUND);
        assertRefused(() -> api.recurringJob("reports.daily"), Reason.NOT_FOUND);
    }

    @Test
    void serversAreListedWithTheirHeartbeats() {
        storage.heartbeat(new ServerInfo("server-1", "host-1:123", List.of("default", "mail"), 8));
        clock.advance(Duration.ofSeconds(15));
        storage.heartbeat(new ServerInfo("server-1", "host-1:123", List.of("default", "mail"), 8));

        assertThat(api.servers()).containsExactly(new ServerView("server-1", "host-1:123", List.of("default", "mail"), 8,
                START.toString(), START.plusSeconds(15).toString()));
    }

    // ------------------------------------------------------------------ helpers

    private DashboardApi readOnlyApi() {
        return new DashboardApi(storage, new JacksonJsonMapper(), clock, true);
    }

    private List<Job> enqueue(int count) {
        return IntStream.range(0, count).mapToObj(i -> {
            clock.advance(Duration.ofMillis(1));
            return storage.create(TestJobs.enqueued("default", clock));
        }).toList();
    }

    private Job claimOne() {
        storage.create(TestJobs.enqueued("work", clock));
        return storage.claim(new ClaimRequest("work", "worker-1", 1, Duration.ofMinutes(5))).getFirst();
    }

    private Job failed() {
        storage.create(TestJobs.enqueued("fail", clock));
        Job claimed = storage.claim(new ClaimRequest("fail", "worker-1", 1, Duration.ofMinutes(5))).getFirst();
        return storage.fail(claimed, JobFailure.of(new IOException("disk full")));
    }

    private static RecurringJobDefinition recurring(String id) {
        return new RecurringJobDefinition(id, Schedule.every(Duration.ofMinutes(15)), "reports.build", "default",
                "Build report", "{}", List.of(), Map.of(), 3, MissedRunPolicy.RUN_ONCE);
    }

    private static List<String> ids(JobPage page) {
        return page.items().stream().map(JobSummary::id).toList();
    }

    private static String id(List<Job> jobs, int index) {
        return jobs.get(index).id().toString();
    }

    private static void assertRefused(Runnable call, Reason reason) {
        assertThatThrownBy(call::run)
                .isInstanceOfSatisfying(DashboardApiException.class, e -> assertThat(e.reason()).isEqualTo(reason));
    }

    /** A view of a storage that is only a {@link JobStorage}, without recurring jobs. */
    private static JobStorage jobStorageOnly(JobStorage storage) {
        return (JobStorage) Proxy.newProxyInstance(JobStorage.class.getClassLoader(), new Class<?>[] {JobStorage.class},
                (_, method, args) -> invoke(storage, method, args));
    }

    private static Object invoke(Object target, Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    /** Moves a job on behind the API's back the first time the API reads it, so its write conflicts. */
    private static final class RacingStorage {

        private final InMemoryJobStorage storage;
        private final JobId racedId;
        private int staleReads;

        RacingStorage(InMemoryJobStorage storage, JobId racedId) {
            this.storage = storage;
            this.racedId = racedId;
        }

        JobStorage proxy() {
            return (JobStorage) Proxy.newProxyInstance(JobStorage.class.getClassLoader(),
                    new Class<?>[] {JobStorage.class}, (_, method, args) -> {
                        Object result = invoke(storage, method, args);
                        if (method.getName().equals("find") && racedId.equals(args[0]) && staleReads == 0) {
                            staleReads++;
                            Job read = storage.find(racedId).orElseThrow();
                            // Another writer moves the job to SCHEDULED; the API's write then conflicts.
                            storage.reschedule(read, read.updatedAt().plusSeconds(60), "retry");
                        }
                        return result;
                    });
        }
    }
}
