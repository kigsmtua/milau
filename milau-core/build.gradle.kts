plugins {
    id("milau.java-library")
}

description = "Milau core: job model, client API, storage SPI, the in-memory provider and the background job server."

dependencies {
    api(libs.slf4j.api)
    // The default JsonMapper; JacksonJsonMapper exposes Jackson types, so it is part of the API.
    // An application that plugs in a different JsonMapper can exclude it.
    api(libs.jackson.databind)

    testImplementation(project(":milau-test-fixtures"))
}

// The documented job descriptor example and the cron conformance corpus are test fixtures, so the
// docs cannot drift from the code.
tasks.processTestResources {
    from(rootProject.layout.projectDirectory.file("docs/schemas/job-descriptor-v1.example.json"))
    from(rootProject.layout.projectDirectory.file("docs/conformance/cron-v1.json"))
}
