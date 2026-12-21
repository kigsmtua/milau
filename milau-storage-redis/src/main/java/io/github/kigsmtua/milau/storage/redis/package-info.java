/**
 * {@link io.github.kigsmtua.milau.storage.redis.RedisJobStorage}: the Milau storage provider for
 * Redis 7 and later, with every multi-key change in one atomic Lua script, sorted sets for each
 * queue's ready jobs and for lease expiry, and claims that reserve jobs for the length of their
 * lease.
 *
 * <p>The package root follows the placeholder {@code milauGroup} and will move with it once the
 * organisation domain is decided.
 */
package io.github.kigsmtua.milau.storage.redis;
