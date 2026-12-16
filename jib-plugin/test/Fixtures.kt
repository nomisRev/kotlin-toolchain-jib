package io.ktor.toolchain.jib

import com.google.cloud.tools.jib.api.buildplan.ContainerBuildPlan
import com.google.cloud.tools.jib.api.buildplan.FileEntriesLayer
import com.google.cloud.tools.jib.api.buildplan.FileEntry
import com.google.cloud.tools.jib.api.buildplan.FilePermissions
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.Attributes
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import java.util.jar.Manifest
import kotlin.io.path.createDirectories
import kotlin.io.path.createTempDirectory
import kotlin.io.path.outputStream
import kotlin.io.path.readText

/** A temp directory per test class instance; JUnit creates one instance per test. */
abstract class TempDirTest {
    val tmp: Path = createTempDirectory("jib-plugin-test")

    @kotlin.test.AfterTest
    fun deleteTmp() {
        tmp.toFile().deleteRecursively()
    }

    fun directoryIndex(): Path = tmp.resolve("directory.index").also { indexJibDirectory(tmp.resolve("jib"), it) }

    /** Writes a JAR with the given entries; [mainClass] goes into the manifest when set. */
    fun jar(relative: String, mainClass: String? = null, entries: Map<String, ByteArray> = emptyMap()): Path {
        val path = tmp.resolve(relative).also { it.parent.createDirectories() }
        val manifest = Manifest().apply {
            mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
            if (mainClass != null) mainAttributes[Attributes.Name.MAIN_CLASS] = mainClass
        }
        JarOutputStream(path.outputStream(), manifest).use { out ->
            entries.forEach { (name, bytes) ->
                out.putNextEntry(JarEntry(name))
                out.write(bytes)
                out.closeEntry()
            }
        }
        return path
    }

    /** A module with an application JAR (`Main-Class: app.MainKt` unless overridden) and an empty classes directory. */
    fun jibBuild(
        dependencies: List<Path> = emptyList(),
        appJar: Path = jar("module/app.jar", mainClass = "app.MainKt"),
        application: JibApplicationConfig = JibApplicationConfig(),
        container: JibContainerConfig = JibContainerConfig(),
        targetJavaVersion: Int = 21,
        extraDirectories: List<ExtraDirectory> = emptyList(),
        extraPermissions: Map<String, FilePermissions> = emptyMap(),
    ) = JibBuild(
        module = ModuleOutputs(
            runtimeClasspath = dependencies + listOf(appJar), // not `+ appJar`: a Path is an Iterable of its name segments
            jar = appJar,
            classes = tmp.resolve("module/classes").createDirectories(),
            resourceDirectories = emptyList(),
        ),
        targetJavaVersion = targetJavaVersion,
        // `scratch` needs no registry: building the plan, and even a tar, works offline.
        from = JibImage("scratch"),
        to = JibImage("test/image"),
        application = application,
        container = container,
        extraDirectories = extraDirectories,
        extraPermissions = extraPermissions,
        workDir = tmp.resolve("work"),
    )
}

fun JibBuild.plan(): ContainerBuildPlan = containerBuilder().toContainerBuildPlan()

fun ContainerBuildPlan.entries(): List<FileEntry> = layers.filterIsInstance<FileEntriesLayer>().flatMap { it.entries }

fun ContainerBuildPlan.entry(path: String): FileEntry = entries().single { it.extractionPath.toString() == path }

fun ContainerBuildPlan.entryOrNull(path: String): FileEntry? = entries().singleOrNull { it.extractionPath.toString() == path }

/** The content Jib copies to [path] in the image. */
fun ContainerBuildPlan.contentOf(path: String): String = entry(path).sourceFile.readText()

fun Path.write(text: String): Path = also { it.parent.createDirectories(); Files.writeString(it, text) }
