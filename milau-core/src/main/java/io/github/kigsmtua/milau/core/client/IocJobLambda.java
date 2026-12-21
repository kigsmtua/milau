package io.github.kigsmtua.milau.core.client;

import java.io.Serializable;

/**
 * A job written as a lambda that calls one method on a service the background job server resolves:
 * {@code (Mailer mailer) -> mailer.sendWelcome(userId)}. Pass it to {@link JobClient#enqueue(IocJobLambda)},
 * naming the service with a type witness: {@code client.<Mailer>enqueue(m -> m.sendWelcome(userId))}. The
 * lambda never runs where it is written.
 *
 * <p>When the job runs, the server's {@link io.github.kigsmtua.milau.core.lambda.JobActivator} supplies
 * the service, for example a bean from an IoC container, and the server calls the method on it. The
 * same rules as {@link JobLambda} apply to the method's arguments; the service itself may only be the
 * object the method is called on.
 *
 * @param <S> the service type the server resolves
 */
@FunctionalInterface
public interface IocJobLambda<S> extends Serializable {

    /**
     * The call the job makes on {@code service}. Milau reads it; it never calls it.
     *
     * @param service the service the server resolves
     * @throws Exception whatever the method throws
     */
    void run(S service) throws Exception;
}
