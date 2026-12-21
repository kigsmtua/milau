package io.github.kigsmtua.milau.dashboard.api;

/**
 * What one job's part of a bulk action did.
 *
 * @param id the job id as given
 * @param ok whether the job was changed
 * @param state the job's state afterwards, or {@code null} if there is no such job
 * @param error why the job was not changed, or {@code null} if it was
 */
public record ActionResult(String id, boolean ok, String state, String error) {
}
