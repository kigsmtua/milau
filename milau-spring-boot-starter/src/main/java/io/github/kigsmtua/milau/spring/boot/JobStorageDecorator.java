package io.github.kigsmtua.milau.spring.boot;

import io.github.kigsmtua.milau.core.storage.JobStorage;

/**
 * Wraps the storage that the auto-configured clients and background job server use, for example to
 * measure its calls. Every bean of this type is applied, in {@code @Order}, the first one closest to
 * storage. The {@link JobStorage} bean itself is not wrapped, so it keeps its type.
 */
@FunctionalInterface
public interface JobStorageDecorator {

    /**
     * Wraps a storage.
     *
     * @param storage the storage
     * @return the wrapped storage; it must be a
     *     {@link io.github.kigsmtua.milau.core.storage.RecurringJobStorage} if {@code storage} is one
     */
    JobStorage decorate(JobStorage storage);
}
