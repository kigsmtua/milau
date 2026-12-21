package io.github.kigsmtua.milau.dashboard.api;

import java.util.List;

/**
 * What a bulk action did, job by job.
 *
 * @param changed how many jobs were changed
 * @param refused how many jobs were not
 * @param results one result per job id, in the order given
 */
public record BulkResult(int changed, int refused, List<ActionResult> results) {
}
