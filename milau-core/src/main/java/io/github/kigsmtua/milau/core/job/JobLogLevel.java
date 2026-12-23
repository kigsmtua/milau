package io.github.kigsmtua.milau.core.job;

/** How serious a {@link JobLogLine} is, least serious first. */
public enum JobLogLevel {

    /** Detail that helps to follow what the job does. */
    DEBUG,

    /** Normal progress of the job. */
    INFO,

    /** Something unexpected the job coped with. */
    WARN,

    /** Something that went wrong. */
    ERROR
}
