import com.github.gradle.node.npm.task.NpmTask

plugins {
    id("milau.published-library")
    alias(libs.plugins.node.gradle)
}

description = "Milau dashboard: an embeddable web server with a JSON REST and SSE API and a single-page web UI."

dependencies {
    api(project(":milau-core"))

    testImplementation(project(":milau-test-fixtures"))
    testRuntimeOnly(libs.slf4j.simple)
}

// The SPA in src/main/frontend is built with Vite and packed into the jar, so the dashboard needs no
// Node.js at run time. The build downloads its own Node.js; no local install is needed.
node {
    version = "26.15.1"
    download = true
    // The Node.js repository is declared in settings.gradle.kts, because projects may not add their own.
    distBaseUrl = null as String?
    npmInstallCommand = "ci"
    nodeProjectDir = layout.projectDirectory.dir("src/main/frontend")
}

val frontendDir = layout.projectDirectory.dir("src/main/frontend")
val frontendDist = layout.buildDirectory.dir("frontend")

val buildFrontend = tasks.register<NpmTask>("buildFrontend") {
    description = "Type-checks the dashboard SPA and builds it with Vite."
    group = LifecycleBasePlugin.BUILD_GROUP
    dependsOn(tasks.named("npmInstall"))
    npmCommand = listOf("run", "build")
    // Relative to the frontend directory, so the task's inputs, and its build cache key, do not depend
    // on where the project is checked out.
    args = listOf("--", "--outDir", "../../../build/frontend", "--emptyOutDir")
    inputs.dir(frontendDir.dir("src"))
    inputs.files(
        frontendDir.file("index.html"),
        frontendDir.file("package.json"),
        frontendDir.file("package-lock.json"),
        frontendDir.file("tsconfig.json"),
        frontendDir.file("vite.config.ts"),
    )
    outputs.dir(frontendDist)
    outputs.cacheIf { true }
}

// Static assets are served from this package on the classpath.
tasks.processResources {
    from(buildFrontend) {
        into("io/github/kigsmtua/milau/dashboard/ui")
    }
}

// The SPA bundles React, whose MIT license asks for its text to come along. react-dom and scheduler,
// also in the bundle, have the same one.
tasks.jar {
    dependsOn(tasks.named("npmInstall"))
    metaInf {
        from(frontendDir.file("node_modules/react/LICENSE")) {
            into("licenses/react")
        }
    }
}

// Starts a dashboard over in-memory storage with a background job server making demo jobs:
// ./gradlew :milau-dashboard:demo, then open http://localhost:8000.
tasks.register<JavaExec>("demo") {
    description = "Runs the dashboard over in-memory storage with demo jobs, on http://localhost:8000."
    group = "application"
    classpath = sourceSets["test"].runtimeClasspath
    mainClass = "io.github.kigsmtua.milau.dashboard.DashboardDemo"
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(25) }
}
