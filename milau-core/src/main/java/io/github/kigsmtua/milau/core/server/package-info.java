/**
 * The background job server: {@link io.github.kigsmtua.milau.core.server.BackgroundJobServer} claims
 * jobs from storage and runs them, {@link io.github.kigsmtua.milau.core.server.JobFilter}s hook into
 * every job, and {@link io.github.kigsmtua.milau.core.server.RetryFilter} retries failed attempts
 * with exponential back-off.
 */
package io.github.kigsmtua.milau.core.server;
