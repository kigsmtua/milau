package io.github.kigsmtua.milau.core.server;

/** Where a {@link BackgroundJobServer} is in its life. It only ever moves forward. */
public enum ServerState {

    /** Built, not started. */
    NEW,

    /** Started: it runs jobs, and claims them unless it is {@linkplain BackgroundJobServer#pause() paused}. */
    RUNNING,

    /** Shutting down: it claims no more jobs and waits for the running ones. */
    STOPPING,

    /** Closed. A closed server cannot be started again. */
    STOPPED
}
