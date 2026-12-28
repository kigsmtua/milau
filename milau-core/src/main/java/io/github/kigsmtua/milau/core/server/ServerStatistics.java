package io.github.kigsmtua.milau.core.server;

/**
 * How many attempts one {@link BackgroundJobServer} has finished since it was created, by the outcome
 * it stored. Attempts it lost or handed back at shutdown are not counted.
 *
 * @param succeeded attempts that completed their job
 * @param retried failed attempts whose job was scheduled for a retry
 * @param failed jobs moved to FAILED
 */
public record ServerStatistics(long succeeded, long retried, long failed) {}
