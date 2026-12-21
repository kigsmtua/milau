package io.github.kigsmtua.milau.dashboard.api;

import java.util.List;

/**
 * One page of the jobs in a state.
 *
 * @param state the state's name
 * @param order {@code newest} or {@code oldest} first, by creation
 * @param offset how many jobs come before this page in that order
 * @param limit the page size asked for
 * @param total how many jobs the state holds
 * @param items the jobs on this page
 */
public record JobPage(String state, String order, int offset, int limit, long total, List<JobSummary> items) {
}
