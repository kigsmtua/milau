package io.github.kigsmtua.milau.storage.redis;

/** The conformance suite on Redis 8, the newest release. */
class Redis8JobStorageConformanceTest extends RedisJobStorageConformanceTest {

    @Override
    RedisTestServer server() {
        return RedisTestServer.REDIS_8;
    }
}
