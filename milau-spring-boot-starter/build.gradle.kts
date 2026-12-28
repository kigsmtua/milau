plugins {
    id("milau.published-library")
}

description = "Spring Boot 3 and 4 auto-configuration for Milau: the clients, the background job server, " +
    "storage selection, a JobActivator that resolves beans, @Recurring scanning, health and metrics."

dependencies {
    api(project(":milau-core"))
    // Metrics turn on when the application has Micrometer; the starter does not bring it.
    api(project(":milau-micrometer")) {
        exclude(group = "io.micrometer")
    }

    // The application brings Spring Boot, at its own version (3.5 or 4.x), and whichever storage
    // module, actuator and Micrometer it uses: the auto-configuration adapts to what is there.
    compileOnly(libs.spring.boot.autoconfigure)
    compileOnly(project(":milau-storage-postgres"))
    compileOnly(project(":milau-storage-redis"))
    compileOnly(libs.spring.data.redis)
    // Only so javac can read LettuceConnectionFactory's signatures.
    compileOnly(libs.lettuce.core)
    compileOnly(libs.micrometer.core)
    // Health indicators for both lines: Spring Boot 4 moved health into spring-boot-health, under a
    // new package; Spring Boot 3 keeps it in spring-boot-actuator.
    compileOnly(libs.spring.boot.health)
    compileOnly(libs.spring.boot3.actuator)

    // Writes META-INF/spring-configuration-metadata.json for the milau.* properties.
    annotationProcessor(libs.spring.boot.configuration.processor)

    testImplementation(libs.spring.boot.autoconfigure)
    testImplementation(libs.spring.boot.test)
    testImplementation(libs.spring.boot.jdbc)
    testImplementation(libs.spring.boot.health)
    testImplementation(libs.spring.boot.data.redis)
    testImplementation(project(":milau-test-fixtures"))
    testImplementation(project(":milau-opentelemetry"))
    testImplementation(libs.opentelemetry.sdk.testing)
    testImplementation(project(":milau-storage-postgres"))
    testImplementation(project(":milau-storage-redis"))
    testImplementation(libs.spring.data.redis)
    testImplementation(libs.lettuce.core)
    testImplementation(libs.micrometer.core)
    testImplementation(libs.hikaricp)
    testImplementation(libs.postgresql)
    testImplementation(platform(libs.testcontainers.bom))
    testImplementation(libs.testcontainers.core)
    testImplementation(libs.testcontainers.postgresql)
    testRuntimeOnly(libs.slf4j.simple)
    // The tests tagged boot3 use Spring Boot 3's health API; they run only in boot3Test.
    testCompileOnly(libs.spring.boot3.actuator)
}

tasks.compileJava {
    // The configuration processor claims only the annotations it reads; the rest are not an error.
    options.compilerArgs.add("-Xlint:-processing")
    // The processor merges META-INF/additional-spring-configuration-metadata.json from the resources.
    inputs.files(tasks.processResources)
}

// The tests run twice: `test` on Spring Boot 4 and `boot3Test` on Spring Boot 3, with the same test
// classes. Tests that use one line's API carry the tag of that line and run only on it.
val boot4Tag = "boot4"
val boot3Tag = "boot3"

val boot3TestRuntimeClasspath = configurations.create("boot3TestRuntimeClasspath") {
    description = "The test runtime classpath on Spring Boot 3."
    isCanBeConsumed = false
    isCanBeResolved = true
    extendsFrom(
        configurations.implementation.get(),
        configurations.runtimeOnly.get(),
        configurations.testImplementation.get(),
        configurations.testRuntimeOnly.get(),
    )
    attributes {
        attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
        attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
        attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
        attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.EXTERNAL))
        attribute(TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE, objects.named(TargetJvmEnvironment.STANDARD_JVM))
        attribute(TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 25)
    }
    // Spring Boot 4 modules that Spring Boot 3 does not have: their classes are in
    // spring-boot-autoconfigure and spring-boot-actuator there.
    exclude(group = "org.springframework.boot", module = "spring-boot-health")
    exclude(group = "org.springframework.boot", module = "spring-boot-jdbc")
    exclude(group = "org.springframework.boot", module = "spring-boot-data-redis")
    val versions = libs.versions
    resolutionStrategy.eachDependency {
        when (requested.group) {
            "org.springframework.boot" -> useVersion(versions.spring.boot3.get())
            "org.springframework" -> useVersion(versions.spring.framework6.get())
            "org.springframework.data" -> useVersion(versions.spring.data.redis3.get())
            "io.lettuce" -> useVersion(versions.lettuce6.get())
        }
    }
}

dependencies {
    add(boot3TestRuntimeClasspath.name, libs.spring.boot3.actuator)
}

tasks.test {
    useJUnitPlatform {
        excludeTags(boot3Tag)
    }
}

val boot3Test = tasks.register<Test>("boot3Test") {
    description = "Runs the tests on Spring Boot 3."
    group = LifecycleBasePlugin.VERIFICATION_GROUP
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().output + sourceSets.main.get().output + boot3TestRuntimeClasspath
    useJUnitPlatform {
        excludeTags(boot4Tag)
    }
    shouldRunAfter(tasks.test)
}

tasks.check {
    dependsOn(boot3Test)
}
