package io.ktor.toolchain.jib

import com.google.cloud.tools.jib.api.buildplan.ContainerBuildPlan
import com.google.cloud.tools.jib.api.buildplan.FileEntriesLayer
import com.google.cloud.tools.jib.api.buildplan.FileEntry
import org.jetbrains.amper.plugins.Classpath
import org.jetbrains.amper.plugins.CompilationArtifact
import org.jetbrains.amper.plugins.Dependency
import org.jetbrains.amper.plugins.ModuleSources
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

    private val self = object : Dependency.Local {
        override val modulePath: Path = tmp
    }

    private fun artifact(path: Path, kind: CompilationArtifact.Kind) = object : CompilationArtifact {
        override val from = self
        override val kind = kind
        override val artifact = path
    }

    /** Exercise the same settings interfaces as task actions, with a scratch base for offline builds. */
    internal fun jibBuild(
        dependencies: List<Path> = emptyList(),
        appJar: Path = jar("module/app.jar", mainClass = "app.MainKt"),
        application: ApplicationSettings = applicationSettings(),
        container: ContainerSettings = containerSettings(),
        targetJavaVersion: Int = 21,
        extraDirectories: List<ExtraDirectorySettings> = emptyList(),
        extraPermissions: Map<String, String> = emptyMap(),
        from: BaseImageSettings = baseImage("scratch"),
        to: TargetImageSettings = targetImage("test/image"),
        moduleVersion: String? = null,
        javaRelease: Int? = null,
        dockerExecutable: String? = null,
    ): JibBuild {
        val app = object : JvmApp {
            override val name = "auth-demo"
            override val version = moduleVersion
            override val jdkVersion = targetJavaVersion
            override val javaRelease = javaRelease
            override val jar = artifact(appJar, CompilationArtifact.Kind.Jar)
            override val classes = artifact(tmp.resolve("module/classes").createDirectories(), CompilationArtifact.Kind.Classes)
            override val resources = object : ModuleSources {
                override val from = self
                override val sourceDirectories = emptyList<Path>()
            }
            override val runtimeClasspath = object : Classpath {
                override val resolvedFiles = dependencies + listOf(appJar)
                override val dependencies = emptyList<Dependency>()
            }
        }
        val settings = object : JibSettings {
            override val from = from
            override val to = to
            override val application = application
            override val container = container
            override val extraDirectories = object : ExtraDirectoriesSettings {
                override val paths = extraDirectories
                override val permissions = extraPermissions
            }
            override val dockerClient = object : DockerClientSettings {
                override val executable = dockerExecutable
            }
            override val outputPaths = outputPaths()
        }
        return JibBuild(app, settings, tmp.resolve("work"))
    }
}

internal fun JibBuild.plan(): ContainerBuildPlan = containerBuilder().toContainerBuildPlan()

fun ContainerBuildPlan.entries(): List<FileEntry> = layers.filterIsInstance<FileEntriesLayer>().flatMap { it.entries }

fun ContainerBuildPlan.entry(path: String): FileEntry = entries().single { it.extractionPath.toString() == path }

fun ContainerBuildPlan.entryOrNull(path: String): FileEntry? = entries().singleOrNull { it.extractionPath.toString() == path }

/** The content Jib copies to [path] in the image. */
fun ContainerBuildPlan.contentOf(path: String): String = entry(path).sourceFile.readText()

fun Path.write(text: String): Path = also { it.parent.createDirectories(); Files.writeString(it, text) }

internal fun baseImage(
    image: String? = null,
    javaVersion: Int? = null,
    credHelper: CredHelperSettings? = null,
    auth: AuthSettings? = null,
    platforms: List<PlatformSettings> = emptyList(),
) = object : BaseImageSettings {
    override val image = image
    override val javaVersion = javaVersion
    override val auth = auth
    override val credHelper = credHelper
    override val platforms = platforms
}

internal fun platform(os: String, architecture: String) = object : PlatformSettings {
    override val os = os
    override val architecture = architecture
}

internal fun targetImage(
    image: String? = null,
    tags: List<String> = emptyList(),
    auth: AuthSettings? = null,
    credHelper: CredHelperSettings? = null,
) = object : TargetImageSettings {
    override val image = image
    override val tags = tags
    override val auth = auth
    override val credHelper = credHelper
}

internal fun applicationSettings(
    mode: ApplicationModeSetting = ApplicationModeSetting.Exploded,
    root: String = "/app",
    mainClass: String? = null,
    jvmFlags: List<String> = emptyList(),
    extraClasspath: List<String> = emptyList(),
) = object : ApplicationSettings {
    override val mode = mode
    override val root = root
    override val mainClass = mainClass
    override val jvmFlags = jvmFlags
    override val extraClasspath = extraClasspath
}

internal fun containerSettings(
    args: List<String>? = null,
    entrypoint: EntrypointSettings? = null,
    environment: Map<String, String> = emptyMap(),
    ports: List<String> = emptyList(),
    user: String? = null,
    workingDirectory: String? = null,
    format: ImageFormatSetting = ImageFormatSetting.Docker,
) = object : ContainerSettings {
    override val args = args
    override val entrypoint = entrypoint
    override val environment = environment
    override val ports = ports
    override val user = user
    override val workingDirectory = workingDirectory
    override val format = format
}

internal fun entrypointSettings(
    mode: EntrypointModeSetting? = null,
    command: List<String> = emptyList(),
) = object : EntrypointSettings {
    override val mode = mode
    override val command = command
}

internal fun outputPaths() = object : OutputPathsSettings {
    override val digest: Path? = null
    override val imageId: Path? = null
    override val imageJson: Path? = null
    override val tar: Path? = null
}

internal fun extraDirectory(
    from: Path,
    into: String = "/",
    includes: List<String> = emptyList(),
    excludes: List<String> = emptyList(),
) = object : ExtraDirectorySettings {
    override val from = from
    override val into = into
    override val includes = includes
    override val excludes = excludes
}

internal fun auth(username: String, variable: String) = object : AuthSettings {
    override val username = username
    override val passwordFromHost = variable
}

internal fun helper(name: String) = object : CredHelperSettings {
    override val helper = name
}
