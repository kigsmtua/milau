// Shared conventions for every Milau module.
plugins {
    `java-library`
}

val libs = versionCatalogs.named("libs")

group = providers.gradleProperty("milauGroup").get()

// Java 25 is the minimum Milau users need.
val minimumJava = 25

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(minimumJava)
    }
    withSourcesJar()
    withJavadocJar()
}

tasks.withType<JavaCompile>().configureEach {
    options.release = minimumJava
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-Xlint:all", "-Werror"))
}

dependencies {
    testImplementation(platform(libs.findLibrary("junit-bom").get()))
    testImplementation(libs.findLibrary("junit-jupiter").get())
    testImplementation(libs.findLibrary("assertj-core").get())
    testRuntimeOnly(libs.findLibrary("junit-platform-launcher").get())
}

// -Pmilau.testJavaVersion=N runs the tests on JDK N while still compiling for Java 25.
val testJavaVersion = providers.gradleProperty("milau.testJavaVersion").map { it.toInt() }

// Chaos tests kill servers and restart databases, so they take minutes. `test` leaves them out;
// `chaosTest` runs only them, and is not part of `build`.
val chaosTag = "chaos"

val chaosTest = tasks.register<Test>("chaosTest") {
    description = "Runs the chaos tests: servers killed mid-job, concurrent servers, storage restarts."
    group = LifecycleBasePlugin.VERIFICATION_GROUP
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    // Most modules have no chaos tests.
    failOnNoDiscoveredTests = false
    shouldRunAfter(tasks.named("test"))
}

tasks.withType<Test>().configureEach {
    val chaos = name == chaosTest.name
    useJUnitPlatform {
        if (chaos) includeTags(chaosTag) else excludeTags(chaosTag)
    }
    if (testJavaVersion.isPresent) {
        javaLauncher = javaToolchains.launcherFor {
            languageVersion = JavaLanguageVersion.of(testJavaVersion.get())
        }
    }
    testLogging {
        events("passed", "skipped", "failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
