plugins {
    id("milau.published-library")
}

description = "Milau storage provider for Redis 7 and later."

dependencies {
    api(project(":milau-core"))
    // The builder takes a Jedis UnifiedJedis, so Jedis is part of the API.
    api(libs.jedis)

    testImplementation(project(":milau-test-fixtures"))
    testImplementation(platform(libs.testcontainers.bom))
    testImplementation(libs.testcontainers.junit.jupiter)
    testImplementation(libs.testcontainers.core)
    testRuntimeOnly(libs.slf4j.simple)
}
