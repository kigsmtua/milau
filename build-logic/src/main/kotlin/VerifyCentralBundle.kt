import java.security.MessageDigest
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault
import org.w3c.dom.Element

/**
 * Checks a bundle against https://central.sonatype.org/publish/requirements/ before it is uploaded, so
 * that a mistake shows up in a dry run and not in the Central Portal.
 */
@DisableCachingByDefault(because = "Quicker to run than to cache")
abstract class VerifyCentralBundle : DefaultTask() {

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val bundle: RegularFileProperty

    @get:Input
    abstract val groupId: Property<String>

    @get:Input
    abstract val version: Property<String>

    @get:Input
    abstract val signaturesRequired: Property<Boolean>

    @TaskAction
    fun verify() {
        val file = bundle.get().asFile
        val entries = ZipFile(file).use { zip ->
            zip.entries().asSequence().filter { !it.isDirectory }
                .associate { it.name to zip.getInputStream(it).readBytes() }
        }
        val problems = mutableListOf<String>()
        val group = groupId.get()
        val version = version.get()
        val root = group.replace('.', '/') + "/"

        val modules = entries.keys.mapNotNull { path ->
            val parts = path.removePrefix(root).split('/')
            if (path.startsWith(root) && parts.size == 3 && parts[1] == version) {
                parts[0]
            } else {
                problems += "$path is not a file of $group in version $version"
                null
            }
        }.toSortedSet()
        if (modules.isEmpty()) problems += "The bundle has no modules"

        for (module in modules) {
            val base = "$root$module/$version/$module-$version"
            for (suffix in listOf(".pom", ".jar", "-sources.jar", "-javadoc.jar")) {
                if (base + suffix !in entries) problems += "$base$suffix is missing"
            }
            entries["$base.pom"]?.let { problems += pomProblems(module, it, group, version, modules) }
        }

        val artifacts = entries.filterKeys { path -> NOT_ARTIFACTS.none { path.endsWith(it) } }
        val signed = artifacts.keys.count { "$it.asc" in entries }
        for ((path, content) in artifacts) {
            for ((extension, algorithm) in CHECKSUMS) {
                val stored = entries["$path.$extension"]?.toString(Charsets.US_ASCII)?.trim()
                val actual = MessageDigest.getInstance(algorithm).digest(content).toHexString()
                if (stored != actual) problems += "$path.$extension is ${if (stored == null) "missing" else "wrong"}"
            }
            // Either all files are signed, or none in a dry run without a key.
            if ((signed > 0 || signaturesRequired.get()) && "$path.asc" !in entries) {
                problems += "$path.asc is missing"
            }
        }

        if (problems.isNotEmpty()) {
            throw GradleException("$file does not meet Maven Central's requirements:\n" + problems.joinToString("\n") { "- $it" })
        }
        logger.lifecycle("{} is ready for Maven Central: {}", file, modules.joinToString())
        if (signed == 0) {
            logger.warn("It is NOT signed, because there is no signing key. That is fine for a dry run only.")
        }
    }

    private fun pomProblems(module: String, content: ByteArray, group: String, version: String, modules: Set<String>): List<String> {
        val project = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(content.inputStream()).documentElement
        val missing = REQUIRED_IN_POM
            .filter { project.at(it)?.textContent.isNullOrBlank() }
            .map { "The POM of $module has no $it" }
        val dependencies = project.at("dependencies")?.elements().orEmpty().mapNotNull { dependency ->
            val name = "${dependency.at("groupId")?.textContent}:${dependency.at("artifactId")?.textContent}"
            val wanted = dependency.at("version")?.textContent
            when {
                wanted?.endsWith("-SNAPSHOT") == true -> "$module depends on the snapshot $name:$wanted"
                !name.startsWith("$group:") -> null
                name.substringAfter(':') !in modules -> "$module depends on $name, which is not in the bundle"
                wanted != version -> "$module depends on $name:$wanted instead of $version"
                else -> null
            }
        }
        return missing + dependencies
    }

    private fun Element.elements(): List<Element> =
        (0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }

    private fun Element.at(path: String): Element? =
        path.split('/').fold(this as Element?) { element, name -> element?.elements()?.find { it.tagName == name } }

    private companion object {
        val CHECKSUMS = mapOf("md5" to "MD5", "sha1" to "SHA-1")
        val NOT_ARTIFACTS = listOf(".asc", ".md5", ".sha1", ".sha256", ".sha512")
        val REQUIRED_IN_POM = listOf(
            "groupId", "artifactId", "version", "name", "description", "url",
            "licenses/license/name", "licenses/license/url",
            "developers/developer/name",
            "scm/connection", "scm/developerConnection", "scm/url",
        )
    }
}
