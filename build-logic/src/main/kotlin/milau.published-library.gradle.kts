import org.gradle.api.publish.maven.tasks.PublishToMavenRepository

// Conventions for the modules published to Maven Central, on top of milau.java-library. A module that
// is not published, such as the sample application, applies only milau.java-library.
//
// No remote repository is configured here, so no Gradle task can upload anything. Each module is
// published into its own build directory, and the root project's centralBundle task zips those into
// the bundle that the release workflow uploads to the Central Portal. See RELEASING.md.
plugins {
    id("milau.java-library")
    `maven-publish`
    signing
}

val projectUrl = "https://github.com/kigsmtua/milau"

publishing {
    publications {
        create<MavenPublication>("maven") {
            from(components["java"])
            pom {
                name = project.name
                // Set by the module's build script, after this plugin is applied.
                description = provider { project.description }
                url = projectUrl
                licenses {
                    license {
                        name = "Apache-2.0"
                        url = "https://www.apache.org/licenses/LICENSE-2.0.txt"
                        distribution = "repo"
                    }
                }
                developers {
                    developer {
                        id = "kigsmtua"
                        name = "John Kiragu"
                        url = "https://github.com/kigsmtua"
                    }
                }
                scm {
                    connection = "scm:git:$projectUrl.git"
                    developerConnection = "scm:git:ssh://git@github.com/kigsmtua/milau.git"
                    url = projectUrl
                }
            }
        }
    }
}

// The key comes from the environment, as ORG_GRADLE_PROJECT_signingKey (ASCII-armoured) and
// ORG_GRADLE_PROJECT_signingPassword. Without a key nothing is signed, which is enough for a dry run;
// verifyCentralBundle refuses an unsigned bundle for a real release.
signing {
    val signingKey = providers.gradleProperty("signingKey").filter { it.isNotBlank() }
    isRequired = signingKey.isPresent
    if (signingKey.isPresent) {
        useInMemoryPgpKeys(signingKey.get(), providers.gradleProperty("signingPassword").getOrElse(""))
        sign(publishing.publications)
    }
}

tasks.withType<Jar>().configureEach {
    metaInf {
        from(rootProject.layout.projectDirectory.file("LICENSE"))
        from(rootProject.layout.projectDirectory.file("NOTICE"))
    }
}

tasks.jar {
    manifest {
        attributes("Implementation-Title" to project.name, "Implementation-Version" to project.version)
    }
}

val stagingDirectory = layout.buildDirectory.dir("central-staging")

publishing {
    repositories {
        maven {
            name = "centralStaging"
            url = uri(stagingDirectory)
        }
    }
}

// Files of an earlier version must not end up in the bundle.
val cleanCentralStaging = tasks.register<Delete>("cleanCentralStaging") {
    delete(stagingDirectory)
}

val stage = tasks.withType<PublishToMavenRepository>().named { it.endsWith("ToCentralStagingRepository") }
stage.configureEach { dependsOn(cleanCentralStaging) }

// How the root project gets the staged files.
configurations.consumable("centralStaging") {
    attributes {
        attribute(Usage.USAGE_ATTRIBUTE, objects.named("milau-central-staging"))
    }
    outgoing.artifact(stagingDirectory) { builtBy(stage) }
}
