plugins {
    id("milau.published-library")
}

description = "Milau storage provider for PostgreSQL 16 and later."

dependencies {
    api(project(":milau-core"))
    // Applications bring their own DataSource and pool; the driver is what the provider speaks.
    implementation(libs.postgresql)

    testImplementation(project(":milau-test-fixtures"))
    testImplementation(libs.hikaricp)
    testImplementation(platform(libs.testcontainers.bom))
    testImplementation(libs.testcontainers.junit.jupiter)
    testImplementation(libs.testcontainers.postgresql)
    testRuntimeOnly(libs.slf4j.simple)
}
