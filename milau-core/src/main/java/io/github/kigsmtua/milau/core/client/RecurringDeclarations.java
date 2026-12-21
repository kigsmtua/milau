package io.github.kigsmtua.milau.core.client;

import io.github.kigsmtua.milau.core.job.JobConstraints;
import io.github.kigsmtua.milau.core.json.JsonMapper;
import io.github.kigsmtua.milau.core.lambda.MethodCall;
import io.github.kigsmtua.milau.core.recurring.RecurringJobDefinition;
import io.github.kigsmtua.milau.core.schedule.IntervalSchedule;
import io.github.kigsmtua.milau.core.schedule.Schedule;
import java.lang.reflect.Method;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Reads the recurring jobs that {@link Recurring} annotations declare.
 *
 * <p>{@link JobHandlerRegistry} reads the annotation on its handler classes itself. An IoC
 * integration uses this class for what the registry cannot see: a method annotated with
 * {@link Recurring}, or a handler whose runtime class is a proxy of the annotated class. It hands the
 * definitions to {@link io.github.kigsmtua.milau.core.server.BackgroundJobServer.Builder#recurringJobs}.
 */
public final class RecurringDeclarations {

    private RecurringDeclarations() {
    }

    /**
     * Reads the recurring job a handler class declares.
     *
     * @param handlerClass the handler's class, which may carry {@link Recurring}
     * @param jobType the job type the handler runs; every run has this type and the args {@code {}}
     * @return the definition, or empty if the class is not annotated
     * @throws IllegalArgumentException if the annotation is invalid
     */
    public static Optional<RecurringJobDefinition> ofHandler(Class<?> handlerClass, String jobType) {
        Objects.requireNonNull(handlerClass, "handlerClass");
        Objects.requireNonNull(jobType, "jobType");
        Recurring recurring = handlerClass.getAnnotation(Recurring.class);
        if (recurring == null) {
            return Optional.empty();
        }
        return Optional.of(definition(recurring, "@" + Recurring.class.getSimpleName() + " on "
                + handlerClass.getName(), jobType, jobType, "{}"));
    }

    /**
     * Reads the recurring job a method declares. Every run is a lambda job of type
     * {@value MethodCall#JOB_TYPE} that calls the method through {@code owner}: a background job
     * server asks its {@link io.github.kigsmtua.milau.core.lambda.JobActivator} for an
     * {@code owner} to call it on, unless the method is static. The default job name is the method's,
     * such as {@code Reports.rebuildAll}.
     *
     * @param owner the class the method is called through, such as the class of the bean that has it
     * @param method a method of {@code owner} or of one of its supertypes, or a method that implements
     *     a public method of {@code owner}, such as an interface a proxy is called through; it may
     *     carry {@link Recurring}
     * @param jsonMapper writes the call as the runs' args
     * @return the definition, or empty if the method is not annotated
     * @throws IllegalArgumentException if the annotation is invalid, the method takes parameters, or
     *     {@code owner} does not have the method
     */
    public static Optional<RecurringJobDefinition> ofMethod(Class<?> owner, Method method, JsonMapper jsonMapper) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(method, "method");
        Objects.requireNonNull(jsonMapper, "jsonMapper");
        Recurring recurring = method.getAnnotation(Recurring.class);
        if (recurring == null) {
            return Optional.empty();
        }
        String where = "@" + Recurring.class.getSimpleName() + " on " + owner.getName() + "#" + method.getName();
        if (method.getParameterCount() != 0) {
            throw new IllegalArgumentException(where + " is invalid: a recurring method takes no parameters");
        }
        if (!method.getDeclaringClass().isAssignableFrom(owner) && !implementsMethodOf(owner, method)) {
            throw new IllegalArgumentException(where + " is invalid: " + method.getDeclaringClass().getName()
                    + " declares the method, and " + owner.getName() + " neither is a subtype of it nor has "
                    + "a public method it implements");
        }
        MethodCall call = new MethodCall(owner.getName(), method.getName(), List.of(), List.of(), List.of());
        return Optional.of(definition(recurring, where, MethodCall.JOB_TYPE, call.displayName(),
                call.toArgs(jsonMapper)));
    }

    private static boolean implementsMethodOf(Class<?> owner, Method method) {
        try {
            return owner.getMethod(method.getName()).getDeclaringClass()
                    .isAssignableFrom(method.getDeclaringClass());
        } catch (NoSuchMethodException e) {
            return false;
        }
    }

    private static RecurringJobDefinition definition(Recurring recurring, String where, String type, String name,
            String args) {
        boolean cron = !recurring.cron().isBlank();
        if (cron == !recurring.interval().isBlank()) {
            throw new IllegalArgumentException(where + " needs exactly one of cron and interval");
        }
        try {
            Schedule schedule = cron
                    ? Schedule.cron(recurring.cron(), ZoneId.of(recurring.zone()))
                    : IntervalSchedule.parse(recurring.interval());
            return new RecurringJobDefinition(
                    recurring.id(),
                    schedule,
                    type,
                    recurring.queue(),
                    name,
                    args,
                    List.of(),
                    Map.of(),
                    JobConstraints.DEFAULT_MAX_RETRIES,
                    recurring.missedRunPolicy());
        } catch (IllegalArgumentException | DateTimeException e) {
            throw new IllegalArgumentException(where + " is invalid: " + e.getMessage(), e);
        }
    }
}
