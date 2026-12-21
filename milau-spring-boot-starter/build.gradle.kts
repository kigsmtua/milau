plugins {
    id("milau.java-library")
}

description = "Spring Boot auto-configuration for Milau (placeholder until P4)."

dependencies {
    api(project(":milau-core"))
    api(libs.spring.boot.autoconfigure)

    testImplementation(libs.spring.boot.test)
}
