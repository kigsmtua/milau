package io.github.kigsmtua.milau.spring.boot;

import io.github.kigsmtua.milau.core.storage.JobStorage;
import io.github.kigsmtua.milau.core.storage.RecurringJobStorage;
import org.springframework.beans.factory.ObjectProvider;

/** Applies the {@link JobStorageDecorator} beans to a storage. */
final class DecoratedStorage {

    private DecoratedStorage() {
    }

    static JobStorage of(JobStorage storage, ObjectProvider<JobStorageDecorator> decorators) {
        JobStorage decorated = storage;
        for (JobStorageDecorator decorator : decorators.orderedStream().toList()) {
            JobStorage next = decorator.decorate(decorated);
            if (next == null || decorated instanceof RecurringJobStorage && !(next instanceof RecurringJobStorage)) {
                throw new IllegalStateException("JobStorageDecorator " + decorator + " returned "
                        + (next == null ? "null" : "a storage without recurring jobs") + " for " + decorated);
            }
            decorated = next;
        }
        return decorated;
    }
}
