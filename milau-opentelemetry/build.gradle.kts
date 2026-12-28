plugins {
    id("milau.published-library")
}

description = "OpenTelemetry tracing for Milau: a span per job execution, in the trace that created the job."

dependencies {
    api(project(":milau-core"))
    // The application brings the SDK, or the OpenTelemetry Java agent does.
    api(libs.opentelemetry.api)

    testImplementation(project(":milau-test-fixtures"))
    testImplementation(project(":milau-storage-postgres"))
    testImplementation(libs.opentelemetry.sdk.testing)
    testImplementation(libs.hikaricp)
    testImplementation(platform(libs.testcontainers.bom))
    testImplementation(libs.testcontainers.postgresql)
    testRuntimeOnly(libs.slf4j.simple)
}
