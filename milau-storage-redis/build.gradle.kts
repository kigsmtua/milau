plugins {
    id("milau.java-library")
}

description = "Milau storage provider for Redis (placeholder until P4)."

dependencies {
    api(project(":milau-core"))
    implementation(libs.jedis)

    testImplementation(platform(libs.testcontainers.bom))
    testImplementation(libs.testcontainers.junit.jupiter)
    testImplementation(libs.testcontainers.core)
    testRuntimeOnly(libs.slf4j.simple)
}
