plugins {
    id("milau.published-library")
    // Compiles the Kotlin half of the lambda corpus (src/test/kotlin). The published jar has no
    // Kotlin code and no Kotlin dependency.
    alias(libs.plugins.kotlin.jvm)
}

description = "Milau core: job model, client API, storage SPI, the in-memory provider and the background job server."

dependencies {
    api(libs.slf4j.api)
    // The default JsonMapper; JacksonJsonMapper exposes Jackson types, so it is part of the API.
    // An application that plugs in a different JsonMapper can exclude it.
    api(libs.jackson.databind)

    testImplementation(project(":milau-test-fixtures"))
    testImplementation(libs.kotlin.stdlib)
}

// The documented job descriptor example and the cron conformance corpus are test fixtures, so the
// docs cannot drift from the code.
tasks.processTestResources {
    from(rootProject.layout.projectDirectory.file("docs/schemas/job-descriptor-v1.example.json"))
    from(rootProject.layout.projectDirectory.file("docs/conformance/cron-v1.json"))
}

kotlin {
    compilerOptions {
        // Constructor parameter names let Jackson read Kotlin data classes, as an application
        // would with jackson-module-kotlin.
        javaParameters = true
    }
}
