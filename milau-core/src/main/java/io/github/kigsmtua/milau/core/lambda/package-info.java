/**
 * Lambda jobs: jobs written as {@code () -> service.method(args)}. When a job is created, the lambda's
 * bytecode is read into a {@link io.github.kigsmtua.milau.core.lambda.MethodCall}, stored as a job of
 * type {@value io.github.kigsmtua.milau.core.lambda.MethodCall#JOB_TYPE}; a background job server runs
 * it with a {@link io.github.kigsmtua.milau.core.lambda.MethodJobRunner}, which gets the service from a
 * {@link io.github.kigsmtua.milau.core.lambda.JobActivator}.
 */
package io.github.kigsmtua.milau.core.lambda;
