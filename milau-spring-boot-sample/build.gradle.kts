plugins {
    id("milau.java-library")
    alias(libs.plugins.spring.boot)
}

// A sample application, never published: it shows the Spring Boot starter with PostgreSQL storage, a
// lambda job enqueued from a web request and a recurring job declared with @Recurring.
description = "A sample Spring Boot application of Milau, on PostgreSQL (not published)."

dependencies {
    implementation(platform(libs.spring.boot.dependencies))
    implementation(project(":milau-spring-boot-starter"))
    implementation(project(":milau-storage-postgres"))
    implementation(libs.spring.boot.starter.web)
    implementation(libs.spring.boot.starter.jdbc)
    implementation(libs.spring.boot.starter.actuator)
    runtimeOnly(libs.postgresql)

    testImplementation(libs.spring.boot.starter.test)
    testImplementation(libs.spring.boot.testcontainers)
    testImplementation(platform(libs.testcontainers.bom))
    testImplementation(libs.testcontainers.postgresql)
}
