package io.github.kigsmtua.milau.core.client;

import java.io.Serializable;

/**
 * A job written as a lambda that calls one method: {@code () -> mailer.sendWelcome(userId)}. Pass it
 * to {@link JobClient#enqueue(JobLambda)}; the lambda never runs where it is written.
 *
 * <p>When the job is created, Milau reads the lambda's bytecode and stores the call as data: the
 * method's class, name and parameter types, and each argument as JSON. A background job server
 * later finds the method again, reads the arguments back, gets an instance of the method's class
 * from its {@link io.github.kigsmtua.milau.core.lambda.JobActivator} unless the method is static, and
 * calls it.
 *
 * <p>So the lambda must be exactly one method call, and each argument must be a captured variable, a
 * constant, or a field of either. The object the method is called on is <em>not</em> stored, only
 * its type: the server's activator supplies a fresh one. Anything else, such as arithmetic, a second
 * call or a condition, is rejected when the job is created. See {@code docs/lambda-jobs.md}.
 */
@FunctionalInterface
public interface JobLambda extends Serializable {

    /**
     * The call the job makes. Milau reads it; it never calls it.
     *
     * @throws Exception whatever the method throws
     */
    void run() throws Exception;
}
