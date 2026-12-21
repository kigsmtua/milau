package io.github.kigsmtua.milau.core.recurring;

/**
 * What the scheduler does about runs a recurring job missed because no server was scheduling, for
 * example while every server was down. A slot that came due less than the server's
 * {@code missedRunThreshold} ago is late, not missed: it always gets its run.
 */
public enum MissedRunPolicy {

    /** Replace every missed run with a single run now. The default. */
    RUN_ONCE,

    /** Drop the missed runs and wait for the next slot. */
    SKIP
}
