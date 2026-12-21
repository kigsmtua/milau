package io.github.kigsmtua.milau.storage.redis;

/** The conformance suite on Redis 7, the oldest version Milau supports. */
class Redis7JobStorageConformanceTest extends RedisJobStorageConformanceTest {

    @Override
    RedisTestServer server() {
        return RedisTestServer.REDIS_7;
    }
}
