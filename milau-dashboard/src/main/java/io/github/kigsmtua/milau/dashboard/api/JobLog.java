package io.github.kigsmtua.milau.dashboard.api;

import java.util.List;

/**
 * Lines of a job's log, oldest first. A job keeps only its latest lines, so the first line kept may
 * have a sequence above 1: the ones before it were dropped.
 *
 * @param jobId the job's id
 * @param lines the lines
 */
public record JobLog(String jobId, List<LogLineView> lines) {
}
