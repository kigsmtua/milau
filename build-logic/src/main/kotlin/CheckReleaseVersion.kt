import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault

/** Refuses a snapshot version and, when releasing a tag, a tag or changelog that does not match the version. */
@DisableCachingByDefault(because = "Quicker to run than to cache")
abstract class CheckReleaseVersion : DefaultTask() {

    @get:Input
    abstract val version: Property<String>

    @get:Input
    @get:Optional
    abstract val tag: Property<String>

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val changelog: RegularFileProperty

    @TaskAction
    fun check() {
        val version = version.get()
        if (version.endsWith("-SNAPSHOT")) {
            throw GradleException("Maven Central refuses snapshots, and the version is $version. For a dry run, pass -Pversion=${version.removeSuffix("-SNAPSHOT")}.")
        }
        val tag = tag.orNull ?: return
        if (tag != "v$version") {
            throw GradleException("The tag is $tag, but the version in gradle.properties is $version, whose tag is v$version.")
        }
        val released = Regex("""^## ${Regex.escape(version)} - \d{4}-\d{2}-\d{2}$""")
        if (changelog.get().asFile.readLines().none { released.matches(it.trimEnd()) }) {
            throw GradleException("CHANGELOG.md has no dated heading for this release, such as \"## $version - 2026-01-31\".")
        }
    }
}
