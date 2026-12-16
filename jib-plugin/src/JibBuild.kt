package io.ktor.toolchain.jib

import com.google.cloud.tools.jib.api.Containerizer
import com.google.cloud.tools.jib.api.Credential
import com.google.cloud.tools.jib.api.DockerDaemonImage
import com.google.cloud.tools.jib.api.ImageReference
import com.google.cloud.tools.jib.api.JavaContainerBuilder
import com.google.cloud.tools.jib.api.JibContainer
import com.google.cloud.tools.jib.api.JibContainerBuilder
import com.google.cloud.tools.jib.api.LogEvent
import com.google.cloud.tools.jib.api.Ports
import com.google.cloud.tools.jib.api.RegistryImage
import com.google.cloud.tools.jib.api.TarImage
import com.google.cloud.tools.jib.api.buildplan.AbsoluteUnixPath
import com.google.cloud.tools.jib.api.buildplan.FileEntriesLayer
import com.google.cloud.tools.jib.api.buildplan.FilePermissions
import com.google.cloud.tools.jib.api.buildplan.ImageFormat
import com.google.cloud.tools.jib.api.buildplan.Platform
import com.google.cloud.tools.jib.filesystem.DirectoryWalker
import com.google.cloud.tools.jib.frontend.CredentialRetrieverFactory
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.jar.Attributes
import java.util.jar.JarFile
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.writeText

/** Task inputs plus the image references and paths derived from the module. */
internal class JibBuild(
    val app: JvmApp,
    val settings: JibSettings,
    val workDir: Path,
) {
    val targetJavaVersion = app.javaRelease ?: app.jdkVersion
    private val imageJavaVersion = settings.from.javaVersion ?: app.jdkVersion
    val baseImage = settings.from.image ?: defaultBaseImage(imageJavaVersion)
    val targetImage = targetReference(settings.to.image, app.name, app.version)
    val entrypointMode = settings.container.entrypoint?.mode ?: EntrypointModeSetting.Generated
    val entrypointCommand = settings.container.entrypoint?.command.orEmpty()

    init {
        if (settings.from.image == null || settings.from.javaVersion != null) {
            require(imageJavaVersion >= targetJavaVersion) {
                "You're trying to build an image with Java $imageJavaVersion while the module targets Java $targetJavaVersion. " +
                    "Set 'from.javaVersion' to at least $targetJavaVersion or lower 'settings.jvm.release'."
            }
        }
        if (entrypointMode == EntrypointModeSetting.Custom) {
            require(entrypointCommand.isNotEmpty()) { "Entrypoint mode 'custom' requires a non-empty 'command'" }
        } else {
            require(entrypointCommand.isEmpty()) {
                "Entrypoint 'command' is only allowed when entrypoint mode is 'custom', but mode is '${entrypointMode.name.lowercase()}'"
            }
        }
        if (entrypointMode != EntrypointModeSetting.Generated) {
            require(settings.application.jvmFlags.isEmpty()) {
                "JVM flags ('application.jvmFlags') cannot be configured with entrypoint mode '${entrypointMode.name.lowercase()}'; use mode 'generated' or include JVM flags in the custom command"
            }
        }
    }
}

internal sealed interface JibTarget {
    data object Registry : JibTarget
    data object DockerDaemon : JibTarget
    data class Tar(val path: Path, val outputs: OutputPathsSettings? = null) : JibTarget
}

/** Base image Jib uses when none is configured, matching the Java version the module targets. */
fun defaultBaseImage(javaVersion: Int): String = "eclipse-temurin:$javaVersion-jre"

/**
 * Reads the `Main-Class` the Kotlin Toolchain wrote into the module JAR manifest: `settings.jvm.mainClass`, or the class
 * it detected from `main.kt`. `${module.settings.jvm.mainClass}` is `null` in the detected case, so the JAR is the only source.
 */
fun mainClassOf(jar: Path): String? = JarFile(jar.toFile()).use { file ->
    file.manifest?.mainAttributes?.getValue(Attributes.Name.MAIN_CLASS)
}

/**
 * Builds the image into [target] and reports the result.
 */
internal fun JibBuild.containerize(target: JibTarget): JibContainer {
    val to = settings.to
    val containerizer = when (target) {
        JibTarget.Registry -> Containerizer.to(registryImage(targetImage, to.auth, to.credHelper))
        JibTarget.DockerDaemon -> Containerizer.to(
            DockerDaemonImage.named(targetImage).apply {
                settings.dockerClient.executable?.let { setDockerExecutable(Path.of(it)) }
                setDockerEnvironment(settings.dockerClient.environment)
            },
        )
        is JibTarget.Tar -> Containerizer.to(TarImage.at(target.path).named(targetImage))
    }
    to.tags.forEach(containerizer::withAdditionalTag)
    containerizer
        .setToolName("jib-kotlin-toolchain-plugin")
        .setAllowInsecureRegistries(settings.allowInsecureRegistries)
        .setApplicationLayersCache(moduleCacheDir(workDir, app.name))
        .addEventHandler(LogEvent::class.java, ::log)

    val container = containerBuilder().containerize(containerizer)
    writeOutputs(container, (target as? JibTarget.Tar)?.outputs)
    println(describeResult(container, target))
    return container
}

internal fun JibBuild.containerBuilder(): JibContainerBuilder {
    val from = settings.from
    val application = settings.application
    val container = settings.container
    val extraDirectories = settings.extraDirectories
    val appRoot = AbsoluteUnixPath.get(application.root)
    val platforms = from.platforms.map { platform ->
        require(platform.os.isNotBlank()) { "Platform 'os' cannot be blank" }
        require(platform.architecture.isNotBlank()) { "Platform 'architecture' cannot be blank" }
        Platform(platform.architecture, platform.os)
    }.toSet()
    val permissions = extraDirectories.permissions.mapValues { FilePermissions.fromOctalString(it.value) }

    // Layer like the Jib Gradle plugin: dependencies, snapshot dependencies, project dependencies, then the module.
    val dependencies = app.runtimeClasspath.resolvedFiles.filter { it != app.jar.artifact }
    // Outputs of other modules live in the build directory next to the module JAR (`build/tasks/<task>/<jar>`).
    val buildDir = app.jar.artifact.parent.parent.parent
    val (projectDependencies, externalDependencies) = dependencies.partition { it.startsWith(buildDir) }
    val (snapshotDependencies, releaseDependencies) = externalDependencies.partition { "SNAPSHOT" in it.name }

    // No addJvmFlags/setMainClass: the entrypoint is always set below, and without them
    // JavaContainerBuilder leaves it empty instead of requiring a main class.
    val javaBuilder = JavaContainerBuilder.from(registryImage(baseImage, from.auth, from.credHelper))
        .setAppRoot(appRoot)
        .addDependencies(releaseDependencies)
        .addSnapshotDependencies(snapshotDependencies)
        .addProjectDependencies(projectDependencies)
        .apply {
            if (application.mode == ApplicationModeSetting.Packaged) {
                addToClasspath(app.jar.artifact)
            } else {
                // The Kotlin Toolchain copies resources into the classes directory; keep them in their own layer like Jib.
                val resourceDirectories = app.resources.sourceDirectories.filter { it.isDirectory() }
                val resourceFiles = resourceDirectories.flatMap { dir ->
                    Files.walk(dir).use { files -> files.filter { it.isRegularFile() }.map { dir.relativize(it) }.toList() }
                }.toSet()
                resourceDirectories.forEach { addResources(it) }
                addClasses(app.classes.artifact) { app.classes.artifact.relativize(it) !in resourceFiles }
            }
        }

    val builder = javaBuilder.toContainerBuilder()
    val classpath = javaClasspath(appRoot, builder.placementOf(dependencies))
    val mainClass = mainClassOrNull()

    return builder.apply {
        when (entrypointMode) {
            EntrypointModeSetting.Generated -> setEntrypoint(javaEntrypoint(appRoot, classpath, mainClass))
            EntrypointModeSetting.Custom -> setEntrypoint(entrypointCommand)
            EntrypointModeSetting.Inherit -> setEntrypoint(null as List<String>?)
        }
        addFileEntriesLayer(jvmArgFilesLayer(appRoot, classpath, mainClass))
        container.args?.let { setProgramArguments(it) }
        setEnvironment(container.environment)
        setExposedPorts(Ports.parse(container.ports))
        setVolumes(container.volumes.map(AbsoluteUnixPath::get).toSet())
        setLabels(container.labels)
        setUser(container.user)
        setWorkingDirectory(container.workingDirectory?.let(AbsoluteUnixPath::get))
        setFormat(if (container.format == ImageFormatSetting.OCI) ImageFormat.OCI else ImageFormat.Docker)
        setCreationTime(parseCreationTime(container.creationTime))
        if (platforms.isNotEmpty()) setPlatforms(platforms)
        extraDirectories.paths.forEach { addFileEntriesLayer(it.toLayer(permissions)) }
    }
}

/** `null` when there is none, which is fine for a custom entrypoint; only the default `java` entrypoint requires one. */
private fun JibBuild.mainClassOrNull(): String? = settings.application.mainClass ?: mainClassOf(app.jar.artifact)

/** Like Jib: from Java 9, `-cp @<appRoot>/jib-classpath-file`, so the listed JARs keep their order without a long command line. */
private fun JibBuild.javaEntrypoint(appRoot: AbsoluteUnixPath, classpath: List<String>, mainClass: String?): List<String> {
    requireNotNull(mainClass) {
        "No main class in ${app.jar.artifact.fileName}: set 'application.mainClass' in module.yaml, 'settings.jvm.mainClass', or put the top-level `main` " +
            "function in a file named main.kt in 'src' (the Kotlin Toolchain convention)"
    }
    val classpathArgument = if (targetJavaVersion >= 9) "@${appRoot.resolve(CLASSPATH_FILE)}" else classpath.joinToString(":")
    return listOf("java") + settings.application.jvmFlags + listOf("-cp", classpathArgument, mainClass)
}

private const val CLASSPATH_FILE = "jib-classpath-file"
private const val MAIN_CLASS_FILE = "jib-main-class-file"

/**
 * Where each of [sources] ends up in the image, according to the layers Jib will write. Jib renames JARs that share a
 * file name, so the classpath can't be derived from file names.
 */
private fun JibContainerBuilder.placementOf(sources: List<Path>): Map<Path, AbsoluteUnixPath> {
    val bySource = toContainerBuildPlan().layers
        .filterIsInstance<FileEntriesLayer>()
        .flatMap { it.entries }
        .associate { it.sourceFile to it.extractionPath }
    // associateWith keeps the runtime classpath order, which decides which class wins on duplicates.
    return sources.associateWith { source ->
        bySource[source] ?: error("Bug: $source is on the runtime classpath but was not added to the image")
    }
}

private fun JibBuild.javaClasspath(appRoot: AbsoluteUnixPath, dependencies: Map<Path, AbsoluteUnixPath>): List<String> = buildList {
    val application = settings.application
    addAll(application.extraClasspath)
    if (application.mode == ApplicationModeSetting.Packaged) {
        add("${appRoot.resolve("classpath")}/*")
    } else {
        if (app.resources.sourceDirectories.any { it.isDirectory() }) add(appRoot.resolve("resources").toString())
        add(appRoot.resolve("classes").toString())
    }
    // Enumerate dependencies in resolved order on every supported Java version
    dependencies.values.forEach { add(it.toString()) }
}

/**
 * `<appRoot>/jib-classpath-file` and `<appRoot>/jib-main-class-file`, as the Jib Gradle and Maven plugins write them, so a
 * custom entrypoint can run `java -cp @/app/jib-classpath-file @/app/jib-main-class-file`.
 */
private fun JibBuild.jvmArgFilesLayer(
    appRoot: AbsoluteUnixPath,
    classpath: List<String>,
    mainClass: String?,
): FileEntriesLayer {
    val dir = Files.createDirectories(workDir.resolve("jvm-arg-files"))
    val builder = FileEntriesLayer.builder().setName("jvm arg files")
    val classpathFile = dir.resolve(CLASSPATH_FILE).apply { writeText(classpath.joinToString(":")) }
    builder.addEntry(classpathFile, appRoot.resolve(CLASSPATH_FILE))
    val mainClassFile = dir.resolve(MAIN_CLASS_FILE)
    if (mainClass != null) {
        mainClassFile.writeText(mainClass)
        builder.addEntry(mainClassFile, appRoot.resolve(MAIN_CLASS_FILE))
    } else {
        Files.deleteIfExists(mainClassFile)
    }
    return builder.build()
}

internal fun ExtraDirectorySettings.toLayer(permissions: Map<String, FilePermissions> = emptyMap()): FileEntriesLayer {
    require(from.isDirectory()) { "Extra directory '$from' does not exist or is not a directory" }
    val fileSystem = FileSystems.getDefault()
    val includeMatchers = includes.map { fileSystem.getPathMatcher("glob:$it") }
    val excludeMatchers = excludes.map { fileSystem.getPathMatcher("glob:$it") }

    val permissionGlobs = permissions.map { (pattern, mode) -> fileSystem.getPathMatcher("glob:$pattern") to mode }
    val intoPath = AbsoluteUnixPath.get(into)
    val builder = FileEntriesLayer.builder().setName("extra files")
    DirectoryWalker(from).filterRoot().walk { path ->
        val relative = from.relativize(path)
        val included = includeMatchers.isEmpty() || includeMatchers.any { it.matches(relative) }
        if (!included || excludeMatchers.any { it.matches(relative) }) return@walk
        val target = intoPath.resolve(relative)
        val mode = permissions[target.toString()] ?: permissionGlobs.firstOrNull { (matcher, _) ->
            matcher.matches(Path.of(target.toString()))
        }?.second
        if (mode == null) builder.addEntry(path, target) else builder.addEntry(path, target, mode)
    }
    return builder.build()
}

private fun parseCreationTime(value: String): Instant = when (value) {
    "EPOCH" -> Instant.EPOCH
    "USE_CURRENT_TIMESTAMP" -> Instant.now()
    else -> DateTimeFormatter.ISO_DATE_TIME.parse(value, Instant::from)
}

private fun registryImage(reference: String, auth: AuthSettings?, helper: CredHelperSettings?): RegistryImage {
    val image = ImageReference.parse(reference)
    val registryImage = RegistryImage.named(image)
    val factory = CredentialRetrieverFactory.forImage(image, ::log, helper?.environment.orEmpty())
    require(auth == null || helper == null) {
        "Set either 'username'/'passwordFromHost' or 'credHelper' for $image, not both"
    }
    if (auth != null) registryImage.addCredentialRetriever(factory.known(auth.credential(image), "auth"))
    if (helper != null) registryImage.addCredentialRetriever(factory.dockerCredentialHelper(credHelperExecutable(helper.helper)))
    registryImage.addCredentialRetriever(dockerConfigFile()?.let(factory::dockerConfig) ?: factory.dockerConfig())
    registryImage.addCredentialRetriever(factory.wellKnownCredentialHelpers())
    registryImage.addCredentialRetriever(factory.googleApplicationDefaultCredentials())
    return registryImage
}

internal fun AuthSettings.credential(image: ImageReference, getenv: (String) -> String? = System::getenv): Credential {
    val password = getenv(passwordFromHost)
        ?: error("Host environment variable '$passwordFromHost' (password for $image) is not set")
    return Credential.from(username, password)
}

internal fun credHelperExecutable(helper: String): String =
    if (helper.startsWith("docker-credential-") || Path.of(helper).parent != null) helper else "docker-credential-$helper"

/** `$DOCKER_CONFIG/config.json` when set, as the Docker CLI does; otherwise Jib's default (`~/.docker/config.json`). */
internal fun dockerConfigFile(getenv: (String) -> String? = System::getenv): Path? = getenv("DOCKER_CONFIG")?.takeIf { it.isNotBlank() }?.let { Path.of(it, "config.json") }

private fun JibBuild.writeOutputs(container: JibContainer, outputPaths: OutputPathsSettings?) {
    (outputPaths?.digest ?: workDir.resolve("jib-image.digest")).also { Files.createDirectories(it.parent) }.writeText(container.digest.toString())
    (outputPaths?.imageId ?: workDir.resolve("jib-image.id")).also { Files.createDirectories(it.parent) }.writeText(container.imageId.toString())
    val tags = container.tags.joinToString(",") { "\"$it\"" }
    (outputPaths?.imageJson ?: workDir.resolve("jib-image.json")).also { Files.createDirectories(it.parent) }.writeText(
        """{"image":"${container.targetImage}","imageId":"${container.imageId}","imageDigest":"${container.digest}","tags":[$tags],"imagePushed":${container.isImagePushed}}""",
    )
}

private fun log(event: LogEvent) = when (event.level) {
    LogEvent.Level.ERROR -> System.err.println(event.message)
    LogEvent.Level.WARN -> println("Warning: ${event.message}")
    LogEvent.Level.LIFECYCLE -> println(event.message)
    else -> Unit
}
