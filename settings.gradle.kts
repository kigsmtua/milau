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
    }
}

rootProject.name = "milau"

include(
    "milau-core",
    "milau-storage-postgres",
    "milau-storage-redis",
    "milau-dashboard",
    "milau-spring-boot-starter",
    "milau-test-fixtures",
)
