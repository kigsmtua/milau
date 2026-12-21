plugins {
    id("milau.java-library")
}

description = "Milau storage provider for PostgreSQL (placeholder until P1)."

dependencies {
    api(project(":milau-core"))
    implementation(libs.postgresql)

    testImplementation(platform(libs.testcontainers.bom))
    testImplementation(libs.testcontainers.junit.jupiter)
    testImplementation(libs.testcontainers.postgresql)
    testRuntimeOnly(libs.slf4j.simple)
}
