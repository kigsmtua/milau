package io.github.kigsmtua.milau.core.client;

import io.github.kigsmtua.milau.core.job.JobConstraints;
import io.github.kigsmtua.milau.core.recurring.MissedRunPolicy;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Makes a {@link JobHandler}, or a method with no parameters, run on a schedule.
 *
 * <p>On a handler class, a background job server registers a recurring job for every annotated
 * handler in its registry when it starts; registering is idempotent, so every server can do it.
 *
 * <pre>{@code
 * @JobType("reports.nightly")
 * record NightlyReport() implements JobRequest {}
 *
 * @Recurring(id = "reports.nightly", cron = "0 2 * * *", zone = "Africa/Nairobi")
 * final class NightlyReportHandler implements JobHandler<NightlyReport> {
 *     public void handle(NightlyReport request, JobContext context) { ... }
 * }
 * }</pre>
 *
 * <p>On a method, each run is a lambda job that calls the method, on an object the server's
 * {@link io.github.kigsmtua.milau.core.lambda.JobActivator} supplies unless the method is static.
 * Methods are found by an IoC integration such as the Spring Boot starter, which scans its beans
 * and hands the recurring jobs to the server; {@link RecurringDeclarations#ofMethod} reads one.
 *
 * <pre>{@code
 * @Service
 * class Reports {
 *     @Recurring(id = "reports.rebuild", interval = "PT15M")
 *     public void rebuildAll() { ... }
 * }
 * }</pre>
 *
 * <p>Give exactly one of {@link #cron()} and {@link #interval()}. On a handler, each run's args are
 * the empty JSON object {@code {}}, so the request type should be a record without components. To
 * give runs args, create the recurring job with {@link RecurringJobClient} instead.
 *
 * <p>Removing the annotation does not delete the recurring job: delete it with
 * {@link RecurringJobClient#delete}.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD})
public @interface Recurring {

    /**
     * Returns the recurring job's stable id: up to 128 characters of {@code [A-Za-z0-9._:-]},
     * starting with a letter or digit.
     *
     * @return the id
     */
    String id();

    /**
     * Returns the cron expression, with five or six fields, or a macro such as {@code @daily}.
     *
     * @return the cron expression, or empty when {@link #interval()} is given
     */
    String cron() default "";

    /**
     * Returns the interval, as an ISO-8601 duration such as {@code PT15M}.
     *
     * @return the interval, or empty when {@link #cron()} is given
     */
    String interval() default "";

    /**
     * Returns the time zone the cron expression is read in, such as {@code Europe/Paris}.
     *
     * @return the zone id; default {@code UTC}
     */
    String zone() default "UTC";

    /**
     * Returns the queue the runs go to.
     *
     * @return the queue; default {@code default}
     */
    String queue() default JobConstraints.DEFAULT_QUEUE;

    /**
     * Returns what to do about runs missed while no server was scheduling.
     *
     * @return the policy; default {@link MissedRunPolicy#RUN_ONCE}
     */
    MissedRunPolicy missedRunPolicy() default MissedRunPolicy.RUN_ONCE;
}
