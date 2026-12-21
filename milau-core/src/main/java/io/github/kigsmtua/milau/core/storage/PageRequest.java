package io.github.kigsmtua.milau.core.storage;

/**
 * Asks for one page of a query's results.
 *
 * @param offset how many results to skip
 * @param limit the most results to return, from 1 to {@value #MAX_LIMIT}
 */
public record PageRequest(int offset, int limit) {

    /** The largest page a query returns. */
    public static final int MAX_LIMIT = 1000;

    /** Validates the offset and limit. */
    public PageRequest {
        if (offset < 0) {
            throw new IllegalArgumentException("offset must not be negative: " + offset);
        }
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new IllegalArgumentException(
                    "limit must be between 1 and " + MAX_LIMIT + ", got " + limit);
        }
    }

    /**
     * Asks for the first page.
     *
     * @param limit the page size
     * @return the first page request
     */
    public static PageRequest first(int limit) {
        return new PageRequest(0, limit);
    }

    /**
     * Asks for the page after this one.
     *
     * @return the next page request, of the same size
     */
    public PageRequest next() {
        return new PageRequest(Math.addExact(offset, limit), limit);
    }
}
