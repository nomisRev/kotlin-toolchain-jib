package io.ktor.toolchain.jib

import com.google.cloud.tools.jib.api.Containerizer
import com.google.cloud.tools.jib.api.Credential
import com.google.cloud.tools.jib.api.DockerDaemonImage
import com.google.cloud.tools.jib.api.buildplan.ImageFormat
import com.google.cloud.tools.jib.api.ImageReference
import com.google.cloud.tools.jib.api.JavaContainerBuilder
import com.google.cloud.tools.jib.api.JibContainer
import com.google.cloud.tools.jib.api.JibContainerBuilder
import com.google.cloud.tools.jib.api.LogEvent
import com.google.cloud.tools.jib.api.RegistryImage
import com.google.cloud.tools.jib.api.TarImage
import com.google.cloud.tools.jib.api.buildplan.AbsoluteUnixPath
import com.google.cloud.tools.jib.api.buildplan.FileEntriesLayer
import com.google.cloud.tools.jib.api.buildplan.FilePermissions
import com.google.cloud.tools.jib.api.buildplan.Platform
import com.google.cloud.tools.jib.api.buildplan.Port
import com.google.cloud.tools.jib.filesystem.DirectoryWalker
import com.google.cloud.tools.jib.frontend.CredentialRetrieverFactory
import java.io.File
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.jar.Attributes
import java.util.jar.JarFile
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.isExecutable
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.writeText

/*
 * A plain Kotlin model of a Jib build, shared by the `jib-plugin` and `ktor-plugin` task actions.
 * `@Configurable` settings can't be shared between plugins, so each plugin maps its own settings onto this model.
 */

data class JibPlatform(
    val os: String = "linux",
    val architecture: String = "amd64",
) {
    init {
        require(os.isNotBlank()) { "Platform 'os' cannot be blank" }
        require(architecture.isNotBlank()) { "Platform 'architecture' cannot be blank" }
    }

    override fun toString(): String = "$os/$architecture"
}

data class RegistryCredentials(
    val username: String? = null,
    /** Name of the host environment variable holding the password; read when the build runs. */
    val passwordFromHost: String? = null,
    val credHelper: String? = null,
    val credHelperEnvironment: Map<String, String> = emptyMap(),
)

data class JibImage(
    val reference: String,
    val credentials: RegistryCredentials = RegistryCredentials(),
)

data class ExtraDirectory(
    val from: Path,
    val into: String = "/",
    val includes: List<String> = emptyList(),
    val excludes: List<String> = emptyList(),
)

enum class EntrypointMode {
    Generated,
    Inherit,
    Custom,
}

data class JibEntrypoint(
    val mode: EntrypointMode = EntrypointMode.Generated,
    val command: List<String> = emptyList(),
)

data class JibApplicationConfig(
    val layout: ApplicationLayoutSetting = ApplicationLayoutSetting.Jvm,
    val mode: ApplicationModeSetting = ApplicationModeSetting.Exploded,
    val root: String = "/app",
    val mainClass: String? = null,
    val jvmFlags: List<String> = emptyList(),
    val extraClasspath: List<String> = emptyList(),
)

data class JibContainerConfig(
    val args: List<String>? = null,
    val entrypoint: JibEntrypoint = JibEntrypoint(),
    val environment: Map<String, String> = emptyMap(),
    val ports: List<String> = emptyList(),
    val volumes: List<String> = emptyList(),
    val labels: Map<String, String> = emptyMap(),
    val user: String? = null,
    val workingDirectory: String? = null,
    val format: ImageFormat = ImageFormat.Docker,
    val creationTime: String = "EPOCH",
)

/** The module outputs that go into the image, resolved from `${module.*}` references. */
data class ModuleOutputs(
    val runtimeClasspath: List<Path>,
    val jar: Path,
    val classes: Path,
    val resourceDirectories: List<Path>,
)

data class JibBuild(
    val module: ModuleOutputs,
    /** The Java version the module targets (`settings.jvm.release`, else the JDK version). From 9, `java` reads the classpath from a file. */
    val targetJavaVersion: Int,
    val from: JibImage,
    val to: JibImage,
    val tags: List<String> = emptyList(),
    val platforms: List<JibPlatform> = listOf(JibPlatform("linux", "amd64")),
    val application: JibApplicationConfig = JibApplicationConfig(),
    val container: JibContainerConfig = JibContainerConfig(),
    val extraDirectories: List<ExtraDirectory> = emptyList(),
    val extraPermissions: Map<String, FilePermissions> = emptyMap(),
    val allowInsecureRegistries: Boolean = false,
    /** Directory for the JVM argument files and default image metadata outputs. */
    val workDir: Path,
    val outputPaths: OutputPaths = OutputPaths(workDir),
    /** Jib's application layer cache. The plugins share one per module, so switching tasks reuses layers. */
    val applicationCacheDir: Path = workDir.resolve("cache"),
)

data class OutputPaths(
    val digest: Path,
    val imageId: Path,
    val imageJson: Path,
) {
    constructor(dir: Path) : this(dir.resolve("jib-image.digest"), dir.resolve("jib-image.id"), dir.resolve("jib-image.json"))
}

sealed interface JibTarget {
    data object Registry : JibTarget
    data class DockerDaemon(val executable: String? = null, val environment: Map<String, String> = emptyMap()) : JibTarget
    data class Tar(val path: Path) : JibTarget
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
 * Validates that at most one platform is configured for operations that do not support multi-platform outputs.
 */
private fun JibBuild.requireSinglePlatform(operationName: String) {
    require(platforms.size <= 1) {
        val platformsStr = platforms.joinToString { "$it" }
        "Building multiple platforms ($platformsStr) is not supported by '$operationName'. " +
            "Local and tarball outputs require a single platform; use 'publishImage' to push multi-platform images to a registry."
    }
}

/**
 * Builds the image into [target] and reports the result.
 */
fun JibBuild.containerize(target: JibTarget): JibContainer {
    when (target) {
        is JibTarget.Tar -> requireSinglePlatform("buildImage")
        is JibTarget.DockerDaemon -> requireSinglePlatform("loadImage")
        JibTarget.Registry -> Unit
    }
    val containerizer = when (target) {
        JibTarget.Registry -> Containerizer.to(to.toRegistryImage())
        is JibTarget.DockerDaemon -> Containerizer.to(
            DockerDaemonImage.named(to.reference).apply {
                target.executable?.let { setDockerExecutable(Path.of(it)) }
                setDockerEnvironment(target.environment)
            },
        )
        is JibTarget.Tar -> Containerizer.to(TarImage.at(target.path).named(to.reference))
    }
    tags.forEach(containerizer::withAdditionalTag)
    containerizer
        .setToolName("jib-kotlin-toolchain-plugin")
        .setAllowInsecureRegistries(allowInsecureRegistries)
        .setApplicationLayersCache(applicationCacheDir)
        .addEventHandler(LogEvent::class.java, ::log)

    val container = containerBuilder().containerize(containerizer)
    writeOutputs(container)
    println(describeResult(container, target))
    return container
}

internal fun JibBuild.containerBuilder(): JibContainerBuilder {
    val exposedPorts = parsePorts(container.ports)
    val appRoot = AbsoluteUnixPath.get(application.root)

    // Layer like the Jib Gradle plugin: dependencies, snapshot dependencies, project dependencies, then the module.
    val dependencies = runtimeDependencies()
    // Outputs of other modules live in the build directory next to the module JAR (`build/tasks/<task>/<jar>`).
    val buildDir = module.jar.parent.parent.parent
    val (projectDependencies, externalDependencies) = dependencies.partition { it.startsWith(buildDir) }
    val (snapshotDependencies, releaseDependencies) = externalDependencies.partition { "SNAPSHOT" in it.name }

    // No addJvmFlags/setMainClass: the entrypoint is always set below, and without them
    // JavaContainerBuilder leaves it empty instead of requiring a main class.
    val javaBuilder = JavaContainerBuilder.from(from.toRegistryImage())
        .setAppRoot(appRoot)
        .addDependencies(releaseDependencies)
        .addSnapshotDependencies(snapshotDependencies)
        .addProjectDependencies(projectDependencies)
        .apply {
            if (application.mode == ApplicationModeSetting.Packaged) {
                addToClasspath(module.jar)
            } else {
                // The Kotlin Toolchain copies resources into the classes directory; keep them in their own layer like Jib.
                val resourceDirectories = module.resourceDirectories.filter { it.isDirectory() }
                val resourceFiles = resourceDirectories.flatMap { dir ->
                    Files.walk(dir).use { files -> files.filter { it.isRegularFile() }.map { dir.relativize(it) }.toList() }
                }.toSet()
                resourceDirectories.forEach { addResources(it) }
                addClasses(module.classes) { module.classes.relativize(it) !in resourceFiles }
            }
        }

    val builder = javaBuilder.toContainerBuilder()
    val classpath = javaClasspath(appRoot, builder.placementOf(dependencies))
    val mainClass = mainClassOrNull()

    return builder.apply {
        when (container.entrypoint.mode) {
            EntrypointMode.Generated -> setEntrypoint(javaEntrypoint(appRoot, classpath, mainClass))
            EntrypointMode.Custom -> setEntrypoint(container.entrypoint.command)
            EntrypointMode.Inherit -> setEntrypoint(null as List<String>?)
        }
        addFileEntriesLayer(jvmArgFilesLayer(appRoot, classpath, mainClass))
        container.args?.let { setProgramArguments(it) }
        setEnvironment(container.environment)
        setExposedPorts(exposedPorts)
        setVolumes(container.volumes.map(AbsoluteUnixPath::get).toSet())
        setLabels(container.labels)
        setUser(container.user)
        setWorkingDirectory(container.workingDirectory?.let(AbsoluteUnixPath::get))
        setFormat(container.format)
        setCreationTime(parseCreationTime(container.creationTime))
        if (platforms.isNotEmpty()) setPlatforms(platforms.map { (os, architecture) -> Platform(architecture, os) }.toSet())
        extraDirectories.forEach { addFileEntriesLayer(it.toLayer(extraPermissions)) }
    }
}

/**
 * Runtime dependencies of the module, without its own JAR. Every entry must exist: an image without it fails at runtime.
 * Unlike the Jib Gradle plugin, which silently drops missing files. The Toolchain lists only existing JARs, local modules included.
 */
private fun JibBuild.runtimeDependencies(): List<Path> {
    val entries = module.runtimeClasspath.filter { it != module.jar }
    val missing = entries.filterNot { it.exists() }
    require(missing.isEmpty()) {
        buildString {
            appendLine("The runtime classpath of the module references files that do not exist:")
            missing.forEach { appendLine("  - $it") }
            append("The image would fail at runtime with missing classes. Rebuild with './kotlin build'; if this persists, report it as a Toolchain issue.")
        }
    }
    return entries
}

/** `null` when there is none, which is fine for a custom entrypoint; only the default `java` entrypoint requires one. */
private fun JibBuild.mainClassOrNull(): String? = application.mainClass ?: mainClassOf(module.jar)

/** Like Jib: from Java 9, `-cp @<appRoot>/jib-classpath-file`, so the listed JARs keep their order without a long command line. */
private fun JibBuild.javaEntrypoint(appRoot: AbsoluteUnixPath, classpath: List<String>, mainClass: String?): List<String> {
    requireNotNull(mainClass) {
        "No main class in ${module.jar.fileName}: set 'application.mainClass' in module.yaml, 'settings.jvm.mainClass', or put the top-level `main` " +
            "function in a file named main.kt in 'src' (the Kotlin Toolchain convention)"
    }
    val classpathArgument = if (targetJavaVersion >= 9) "@${appRoot.resolve(CLASSPATH_FILE)}" else classpath.joinToString(":")
    return listOf("java") + application.jvmFlags + listOf("-cp", classpathArgument, mainClass)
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
    addAll(application.extraClasspath)
    if (application.mode == ApplicationModeSetting.Packaged) {
        add("${appRoot.resolve("classpath")}/*")
    } else {
        if (module.resourceDirectories.any { it.isDirectory() }) add(appRoot.resolve("resources").toString())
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

internal fun ExtraDirectory.toLayer(permissions: Map<String, FilePermissions> = emptyMap()): FileEntriesLayer {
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

private val PORT_SPEC = Regex("""([0-9]+)(?:\s*-\s*([0-9]+))?\s*(?:/(tcp|udp))?""", RegexOption.IGNORE_CASE)

private fun parsePorts(specs: List<String>): Set<Port> = buildSet {
    specs.forEachIndexed { index, spec ->
        val field = "container.ports[$index] '$spec'"
        val match = requireNotNull(PORT_SPEC.matchEntire(spec.trim())) {
            "Invalid $field. Expected a port or range with optional /tcp or /udp, e.g. 8080 or 1000-1003/udp."
        }
        val (start, end, protocol) = match.destructured
        val first = start.toIntOrNull()
        val last = end.ifEmpty { start }.toIntOrNull()
        require(first != null && first in 1..65535 && last != null && last in 1..65535) {
            "Invalid $field. Port numbers must be between 1 and 65535."
        }
        require(first <= last) { "Invalid $field. The end of a port range must be at least its start." }
        val udp = protocol.equals("udp", ignoreCase = true)
        for (port in first..last) add(if (udp) Port.udp(port) else Port.tcp(port))
    }
}

private fun parseCreationTime(value: String): Instant = when (value) {
    "EPOCH" -> Instant.EPOCH
    "USE_CURRENT_TIMESTAMP" -> Instant.now()
    else -> DateTimeFormatter.ISO_DATE_TIME.parse(value, Instant::from)
}

private fun JibImage.toRegistryImage(): RegistryImage {
    val imageReference = ImageReference.parse(reference)
    val registryImage = RegistryImage.named(imageReference)
    val factory = CredentialRetrieverFactory.forImage(imageReference, ::log, credentials.credHelperEnvironment)
    when (val explicit = credentials.resolve(imageReference)) {
        is ExplicitCredential.Known -> registryImage.addCredentialRetriever(factory.known(explicit.credential, "auth"))
        is ExplicitCredential.Helper -> registryImage.addCredentialRetriever(factory.dockerCredentialHelper(explicit.executable))
        null -> Unit
    }
    registryImage.addCredentialRetriever(dockerConfigFile()?.let(factory::dockerConfig) ?: factory.dockerConfig())
    registryImage.addCredentialRetriever(factory.wellKnownCredentialHelpers())
    registryImage.addCredentialRetriever(factory.googleApplicationDefaultCredentials())
    return registryImage
}

/** A validated explicit credential source, or `null` to rely on Docker's own configuration. */
internal sealed interface ExplicitCredential {
    data class Known(val credential: Credential) : ExplicitCredential
    data class Helper(val executable: String) : ExplicitCredential
}

internal fun RegistryCredentials.resolve(image: ImageReference, getenv: (String) -> String? = System::getenv): ExplicitCredential? {
    require((username == null) == (passwordFromHost == null)) {
        "Incomplete credentials for $image: set both 'username' and 'passwordFromHost', or neither to use `docker login` credentials"
    }
    require(credHelper == null || username == null) {
        "Set either 'username'/'passwordFromHost' or 'credHelper' for $image, not both"
    }
    return when {
        username != null -> {
            val password = getenv(passwordFromHost!!)
                ?: error("Host environment variable '$passwordFromHost' (password for $image) is not set")
            ExplicitCredential.Known(Credential.from(username, password))
        }
        credHelper != null -> ExplicitCredential.Helper(credHelperExecutable(credHelper, image))
        else -> null
    }
}

/** Like the Jib plugins: a path or full name is used as is, a suffix such as `desktop` is expanded. Fails early if missing. */
internal fun credHelperExecutable(helper: String, image: ImageReference): String {
    val name = if ('/' in helper || helper.startsWith("docker-credential-")) helper else "docker-credential-$helper"
    val found = if ('/' in name) Path.of(name).isExecutable() else onPath(name)
    require(found) {
        "Credential helper '$name' (for $image) was not found. Remove 'credHelper' to use the credentials from `docker login`, " +
            "or install the helper."
    }
    return name
}

private fun onPath(executable: String): Boolean =
    System.getenv("PATH").orEmpty().split(File.pathSeparator).any { dir ->
        Path.of(dir, executable).isExecutable() || Path.of(dir, "$executable.exe").isExecutable()
    }

/** `$DOCKER_CONFIG/config.json` when set, as the Docker CLI does; otherwise Jib's default (`~/.docker/config.json`). */
internal fun dockerConfigFile(getenv: (String) -> String? = System::getenv): Path? = getenv("DOCKER_CONFIG")?.takeIf { it.isNotBlank() }?.let { Path.of(it, "config.json") }

private fun JibBuild.writeOutputs(container: JibContainer) {
    outputPaths.digest.also { Files.createDirectories(it.parent) }.writeText(container.digest.toString())
    outputPaths.imageId.also { Files.createDirectories(it.parent) }.writeText(container.imageId.toString())
    val tags = container.tags.joinToString(",") { "\"$it\"" }
    outputPaths.imageJson.also { Files.createDirectories(it.parent) }.writeText(
        """{"image":"${container.targetImage}","imageId":"${container.imageId}","imageDigest":"${container.digest}","tags":[$tags],"imagePushed":${container.isImagePushed}}""",
    )
}

private fun log(event: LogEvent) = when (event.level) {
    LogEvent.Level.ERROR -> System.err.println(event.message)
    LogEvent.Level.WARN -> println("Warning: ${event.message}")
    LogEvent.Level.LIFECYCLE -> println(event.message)
    else -> Unit
}
