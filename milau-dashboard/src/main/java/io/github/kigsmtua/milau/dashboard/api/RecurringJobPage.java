package io.github.kigsmtua.milau.dashboard.api;

import java.util.List;

/**
 * One page of the recurring jobs, ordered by id.
 *
 * @param offset how many recurring jobs come before this page
 * @param limit the page size asked for
 * @param total how many recurring jobs there are
 * @param items the recurring jobs on this page
 */
public record RecurringJobPage(int offset, int limit, long total, List<RecurringJobView> items) {
}
