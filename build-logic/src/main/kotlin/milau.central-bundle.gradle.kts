// Builds the bundle of a release that the Central Portal takes. Applied to the root project, which
// lists the published modules as centralModules dependencies. Nothing here uploads; see RELEASING.md.
plugins {
    base
}

val releaseVersion = version.toString()

// Set for a real release, such as v1.0.0; absent in a dry run.
val releaseTag = providers.gradleProperty("milau.releaseTag")

val centralModules = configurations.dependencyScope("centralModules") {
    description = "The modules published to Maven Central."
}

val centralStaging = configurations.resolvable("centralStagingFiles") {
    description = "The files of the modules published to Maven Central."
    extendsFrom(centralModules.get())
    attributes {
        attribute(Usage.USAGE_ATTRIBUTE, objects.named("milau-central-staging"))
    }
}

val checkReleaseVersion = tasks.register<CheckReleaseVersion>("checkReleaseVersion") {
    description = "Checks that the version can be released and, for a release tag, matches the tag and the changelog."
    version = releaseVersion
    tag = releaseTag
    changelog = layout.projectDirectory.file("CHANGELOG.md")
}

val zipCentralBundle = tasks.register<Zip>("zipCentralBundle") {
    description = "Zips the published modules in the layout of a Maven repository."
    dependsOn(checkReleaseVersion)
    from(centralStaging)
    // Central makes its own.
    exclude("**/maven-metadata*")
    destinationDirectory = layout.buildDirectory.dir("central")
    archiveFileName = "milau-$releaseVersion-bundle.zip"
}

val verifyCentralBundle = tasks.register<VerifyCentralBundle>("verifyCentralBundle") {
    description = "Checks the bundle against Maven Central's requirements."
    bundle = zipCentralBundle.flatMap { it.archiveFile }
    group = LifecycleBasePlugin.VERIFICATION_GROUP
    groupId = providers.gradleProperty("milauGroup")
    version = releaseVersion
    signaturesRequired = releaseTag.map { true }.orElse(false)
}

tasks.register("centralBundle") {
    description = "Builds and checks the Maven Central bundle, without uploading it. Needs a release version: -Pversion=1.0.0."
    group = PublishingPlugin.PUBLISH_TASK_GROUP
    dependsOn(verifyCentralBundle)
}
