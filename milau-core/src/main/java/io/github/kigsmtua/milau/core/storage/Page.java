package io.github.kigsmtua.milau.core.storage;

import java.util.List;
import java.util.Objects;

/**
 * One page of a query's results.
 *
 * @param <T> the result type
 * @param items the results on this page
 * @param total how many results the whole query has
 * @param request the request this page answers
 */
public record Page<T>(List<T> items, long total, PageRequest request) {

    /** Copies the items and checks the counts agree. */
    public Page {
        items = List.copyOf(Objects.requireNonNull(items, "items"));
        Objects.requireNonNull(request, "request");
        if (items.size() > request.limit()) {
            throw new IllegalArgumentException(
                    "a page holds at most " + request.limit() + " items, got " + items.size());
        }
        if (total < 0) {
            throw new IllegalArgumentException("total must not be negative: " + total);
        }
        if (!items.isEmpty() && total < (long) request.offset() + items.size()) {
            throw new IllegalArgumentException("total " + total + " is less than the "
                    + (request.offset() + items.size()) + " results up to the end of this page");
        }
    }

    /**
     * Tells whether results remain after this page.
     *
     * @return {@code true} if a later page holds more results
     */
    public boolean hasNext() {
        return (long) request.offset() + items.size() < total;
    }
}
