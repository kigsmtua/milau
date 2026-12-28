plugins {
    id("milau.published-library")
}

description = "Micrometer metrics for Milau: jobs, the background job server and storage calls."

dependencies {
    api(project(":milau-core"))
    api(libs.micrometer.core)

    testImplementation(project(":milau-test-fixtures"))
    testImplementation(project(":milau-storage-postgres"))
    // Checks the meter names against the strictest registry.
    testImplementation(libs.micrometer.registry.prometheus)
    testImplementation(libs.hikaricp)
    testImplementation(platform(libs.testcontainers.bom))
    testImplementation(libs.testcontainers.postgresql)
    testRuntimeOnly(libs.slf4j.simple)
}
