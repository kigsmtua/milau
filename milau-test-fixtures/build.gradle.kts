plugins {
    id("milau.published-library")
}

description = "Milau test fixtures: the storage conformance suite every storage provider extends, and helpers for chaos-testing job servers."

dependencies {
    api(project(":milau-core"))
    api(platform(libs.junit.bom))
    api(libs.junit.jupiter.api)
    api(libs.assertj.core)
}
