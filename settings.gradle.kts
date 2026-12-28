pluginManagement {
    includeBuild("build-logic")
}

plugins {
    // Downloads a missing toolchain JDK locally; CI provides its JDKs through setup-java.
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        mavenCentral()
        // The Node.js distribution the dashboard's SPA build downloads (com.github.node-gradle.node).
        // Declared here because project repositories are not allowed.
        ivy {
            name = "Node.js"
            setUrl("https://nodejs.org/dist/")
            patternLayout {
                artifact("v[revision]/[artifact](-v[revision]-[classifier]).[ext]")
            }
            metadataSources {
                artifact()
            }
            content {
                includeModule("org.nodejs", "node")
            }
        }
    }
}

rootProject.name = "milau"

include(
    "milau-core",
    "milau-storage-postgres",
    "milau-storage-redis",
    "milau-dashboard",
    "milau-micrometer",
    "milau-opentelemetry",
    "milau-spring-boot-starter",
    "milau-test-fixtures",
    // Not published: a sample application of the Spring Boot starter.
    "milau-spring-boot-sample",
    // Not published: the load harness behind docs/benchmarks.md.
    "milau-benchmarks",
)
