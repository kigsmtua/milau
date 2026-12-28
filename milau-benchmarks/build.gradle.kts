plugins {
    id("milau.java-library")
}

// A load harness, never published. docs/benchmarks.md explains what it measures and holds the results.
description = "Benchmarks of Milau on in-memory, PostgreSQL and Redis storage (not published)."

dependencies {
    implementation(project(":milau-core"))
    implementation(project(":milau-storage-postgres"))
    implementation(project(":milau-storage-redis"))
    implementation(libs.hikaricp)
    implementation(platform(libs.testcontainers.bom))
    implementation(libs.testcontainers.core)
    implementation(libs.testcontainers.postgresql)
    runtimeOnly(libs.slf4j.simple)
}

// Opt-in: neither `build` nor `test` runs it. Every -Pbenchmark.<option>=<value> reaches the harness,
// for example ./gradlew :milau-benchmarks:benchmark -Pbenchmark.storages=memory,postgres
tasks.register<JavaExec>("benchmark") {
    description = "Measures enqueue throughput, processing throughput and latency on every storage. Needs Docker; takes about 15 minutes."
    group = "benchmark"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass = "io.github.kigsmtua.milau.benchmarks.BenchmarkMain"
    javaLauncher = javaToolchains.launcherFor(java.toolchain)
    // A fixed heap, so that resizing it is not part of what is measured.
    jvmArgs("-Xms4g", "-Xmx4g")
    systemProperty("org.slf4j.simpleLogger.defaultLogLevel", "warn")
    systemProperties(providers.gradlePropertiesPrefixedBy("benchmark.").get())
    args(layout.buildDirectory.dir("benchmark-results").get().asFile.path)
}
