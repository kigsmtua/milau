/**
 * {@link io.github.kigsmtua.milau.storage.postgres.PostgresJobStorage}: the Milau storage provider
 * for PostgreSQL 16 and later, with schema migrations applied on startup, leased claims with
 * {@code FOR UPDATE SKIP LOCKED}, and job creation inside the caller's own transaction.
 *
 * <p>The package root follows the placeholder {@code milauGroup} and will move with it once the
 * organisation domain is decided.
 */
package io.github.kigsmtua.milau.storage.postgres;
