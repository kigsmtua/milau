package io.github.kigsmtua.milau.dashboard.api;

import io.github.kigsmtua.milau.core.job.JobFailure;

/**
 * Why a job attempt failed.
 *
 * @param type the error's type, such as a Java exception class name
 * @param message the error message; empty when there is none
 * @param details further detail, such as a stack trace; {@code null} in job lists, where it is left
 *     out
 */
public record FailureView(String type, String message, String details) {

    static FailureView of(JobFailure failure) {
        return new FailureView(failure.type(), failure.message(), failure.details());
    }

    static FailureView brief(JobFailure failure) {
        return new FailureView(failure.type(), failure.message(), null);
    }
}
