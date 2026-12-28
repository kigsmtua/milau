plugins {
    id("milau.central-bundle")
}

// Every module that applies milau.published-library.
dependencies {
    centralModules(project(":milau-core"))
    centralModules(project(":milau-storage-postgres"))
    centralModules(project(":milau-storage-redis"))
    centralModules(project(":milau-dashboard"))
    centralModules(project(":milau-micrometer"))
    centralModules(project(":milau-opentelemetry"))
    centralModules(project(":milau-spring-boot-starter"))
    centralModules(project(":milau-test-fixtures"))
}
