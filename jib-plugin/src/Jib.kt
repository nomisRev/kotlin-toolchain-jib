package io.ktor.toolchain.jib

import com.google.cloud.tools.jib.api.ImageReference
import com.google.cloud.tools.jib.api.buildplan.FilePermissions
import com.google.cloud.tools.jib.api.buildplan.ImageFormat
import org.jetbrains.amper.plugins.Classpath
import org.jetbrains.amper.plugins.CompilationArtifact
import org.jetbrains.amper.plugins.ExecutionAvoidance
import org.jetbrains.amper.plugins.Input
import org.jetbrains.amper.plugins.ModuleSources
import org.jetbrains.amper.plugins.Output
import org.jetbrains.amper.plugins.TaskAction
import java.nio.file.Path

/** `buildImage`: builds the image into a tarball, by default `<outputDir>/jib-image.tar`. */
@TaskAction(executionAvoidance = ExecutionAvoidance.Disabled)
fun buildImage(
    @Input runtimeClasspath: Classpath,
    @Input jar: CompilationArtifact,
    @Input classes: CompilationArtifact,
    @Input resources: ModuleSources,
    @Input directoryIndex: Path,
    from: BaseImageSettings,
    to: TargetImageSettings,
    application: ApplicationSettings,
    container: ContainerSettings,
    @Input extraDirectories: ExtraDirectoriesSettings,
    files: FilesSettings,
    @Output outputPaths: OutputPathsSettings,
    allowInsecureRegistries: Boolean,
    moduleName: String,
    moduleVersion: String?,
    moduleJdkVersion: Int,
    moduleJavaRelease: Int?,
    @Output outputDir: Path,
) {
    val build = JibSettingsValues(from, to, application, container, extraDirectories, files, outputPaths, allowInsecureRegistries)
        .toBuild(runtimeClasspath, jar, classes, resources, directoryIndex, moduleName, moduleVersion, moduleJdkVersion, moduleJavaRelease, outputDir)
    build.requireSinglePlatform("buildImage")
    build.containerize(JibTarget.Tar(outputPaths.tar ?: outputDir.resolve("jib-image.tar")))
}

/** `loadImage`: builds the image into the configured local Docker daemon. */
@TaskAction(executionAvoidance = ExecutionAvoidance.Disabled)
fun loadImage(
    @Input runtimeClasspath: Classpath,
    @Input jar: CompilationArtifact,
    @Input classes: CompilationArtifact,
    @Input resources: ModuleSources,
    @Input directoryIndex: Path,
    from: BaseImageSettings,
    to: TargetImageSettings,
    application: ApplicationSettings,
    container: ContainerSettings,
    @Input extraDirectories: ExtraDirectoriesSettings,
    files: FilesSettings,
    dockerClient: DockerClientSettings,
    allowInsecureRegistries: Boolean,
    moduleName: String,
    moduleVersion: String?,
    moduleJdkVersion: Int,
    moduleJavaRelease: Int?,
    @Output outputDir: Path,
) {
    val build = JibSettingsValues(from, to, application, container, extraDirectories, files, allowInsecureRegistries = allowInsecureRegistries)
        .toBuild(runtimeClasspath, jar, classes, resources, directoryIndex, moduleName, moduleVersion, moduleJdkVersion, moduleJavaRelease, outputDir)
    build.requireSinglePlatform("loadImage")
    build.containerize(JibTarget.DockerDaemon(dockerClient.executable, dockerClient.environment), nextStep = "./kotlin do runDocker")
}

/** `publishImage`: builds the image and pushes it to `to.image`, which is required. */
@TaskAction(executionAvoidance = ExecutionAvoidance.Disabled)
fun publishImage(
    @Input runtimeClasspath: Classpath,
    @Input jar: CompilationArtifact,
    @Input classes: CompilationArtifact,
    @Input resources: ModuleSources,
    @Input directoryIndex: Path,
    from: BaseImageSettings,
    to: TargetImageSettings,
    application: ApplicationSettings,
    container: ContainerSettings,
    @Input extraDirectories: ExtraDirectoriesSettings,
    files: FilesSettings,
    allowInsecureRegistries: Boolean,
    moduleName: String,
    moduleVersion: String?,
    moduleJdkVersion: Int,
    moduleJavaRelease: Int?,
    @Output outputDir: Path,
) {
    val build = JibSettingsValues(from, to, application, container, extraDirectories, files, allowInsecureRegistries = allowInsecureRegistries)
        .toBuild(runtimeClasspath, jar, classes, resources, directoryIndex, moduleName, moduleVersion, moduleJdkVersion, moduleJavaRelease, outputDir)
    requirePushTarget(build.resolvedExplicitToImage, moduleName, "to.image")
    build.containerize(JibTarget.Registry)
}

/** `runDocker`: builds the image into the local Docker daemon and runs it with `docker run`. */
@TaskAction(executionAvoidance = ExecutionAvoidance.Disabled)
fun runDocker(
    @Input runtimeClasspath: Classpath,
    @Input jar: CompilationArtifact,
    @Input classes: CompilationArtifact,
    @Input resources: ModuleSources,
    @Input directoryIndex: Path,
    from: BaseImageSettings,
    to: TargetImageSettings,
    application: ApplicationSettings,
    container: ContainerSettings,
    @Input extraDirectories: ExtraDirectoriesSettings,
    files: FilesSettings,
    dockerClient: DockerClientSettings,
    allowInsecureRegistries: Boolean,
    run: RunSettings,
    moduleName: String,
    moduleVersion: String?,
    moduleJdkVersion: Int,
    moduleJavaRelease: Int?,
    @Output outputDir: Path,
) {
    val environment = resolveRunEnvironment(run.environment, run.environmentFromHost, dockerClient.environment)

    val build = JibSettingsValues(from, to, application, container, extraDirectories, files, allowInsecureRegistries = allowInsecureRegistries)
        .toBuild(runtimeClasspath, jar, classes, resources, directoryIndex, moduleName, moduleVersion, moduleJdkVersion, moduleJavaRelease, outputDir)
    build.requireSinglePlatform("runDocker")
    build.containerize(JibTarget.DockerDaemon(dockerClient.executable, dockerClient.environment), nextStep = "starting it with docker run (below)")

    if (environment.missing.isNotEmpty()) {
        println("Warning: not set on this machine, so not passed to the container: ${environment.missing.entries.joinToString { (container, host) -> "$host (for $container)" }}")
    }

    val containerName = repositoryNameOf(moduleName)
    val dockerRun = dockerRunCommand(
        executable = dockerClient.executable ?: "docker",
        name = containerName,
        image = build.to.reference,
        portMappings = runPorts(run.ports),
        runEnvironment = environment.values,
    )
    println(dockerRun.command.joinToString(" ")) // safe: names only
    val process = ProcessBuilder(dockerRun.command).inheritIO()
    process.environment().putAll(dockerClient.environment)
    process.environment().putAll(dockerRun.environment)
    val exitCode = process.start().waitFor()
    check(exitCode == 0) {
        "'docker run' exited with code $exitCode. If the name '$containerName' is in use, stop that container first: docker rm -f $containerName"
    }
}

/** `imageConfig`: prints the resolved image configuration and the `runDocker` command. Needs neither Docker nor network access. */
@TaskAction(executionAvoidance = ExecutionAvoidance.Disabled)
fun imageConfig(
    @Input runtimeClasspath: Classpath,
    @Input jar: CompilationArtifact,
    @Input classes: CompilationArtifact,
    @Input resources: ModuleSources,
    @Input directoryIndex: Path,
    from: BaseImageSettings,
    to: TargetImageSettings,
    application: ApplicationSettings,
    container: ContainerSettings,
    @Input extraDirectories: ExtraDirectoriesSettings,
    files: FilesSettings,
    dockerClient: DockerClientSettings,
    allowInsecureRegistries: Boolean,
    run: RunSettings,
    moduleName: String,
    moduleVersion: String?,
    moduleJdkVersion: Int,
    moduleJavaRelease: Int?,
    @Output outputDir: Path,
) {
    val build = JibSettingsValues(from, to, application, container, extraDirectories, files, allowInsecureRegistries = allowInsecureRegistries)
        .toBuild(runtimeClasspath, jar, classes, resources, directoryIndex, moduleName, moduleVersion, moduleJdkVersion, moduleJavaRelease, outputDir)
    val runNames = validateRunEnvironment(run.environment, run.environmentFromHost, dockerClient.environment)
    println(build.describeConfig())
    val runCommand = dockerRunCommand(
        executable = dockerClient.executable ?: "docker",
        name = repositoryNameOf(moduleName),
        image = build.to.reference,
        portMappings = runPorts(run.ports),
        runEnvironment = runNames.associateWith { "" }, // names only
    )
    println("runDocker  ${runCommand.command.joinToString(" ")}")
    if (build.resolvedExplicitToImage == null) println("Note: 'publishImage' needs 'to.image'; the other tasks use the reference above.")
}

internal data class RunEnvironment(
    /** Container name to value, ready for [dockerRunCommand]. */
    val values: Map<String, String>,
    /** Host entries whose host variable isn't set: container name to host name. Reported as a warning. */
    val missing: Map<String, String>,
)

/** `run.ports`: unset publishes `8080:8080`; `[]` publishes nothing. */
internal fun runPorts(ports: List<String>?): List<String> = ports ?: listOf("8080:8080")

private fun validateRunEnvironment(
    environment: Map<String, String>,
    environmentFromHost: Map<String, String>,
    dockerClientEnvironment: Map<String, String>,
): Set<String> {
    val inBoth = environment.keys intersect environmentFromHost.keys
    require(inBoth.isEmpty()) {
        "${inBoth.joinToString()} set in both 'run.environment' and 'run.environmentFromHost'; a container variable can come from only one of them"
    }
    val names = environment.keys + environmentFromHost.keys
    val clashing = names.filter { it.startsWith("DOCKER_") || it in dockerClientEnvironment }
    require(clashing.isEmpty()) {
        "${clashing.joinToString()} in 'run' would also configure the docker CLI that runs the container. " +
            "Rename the variable for the container, or set it with 'container.environment'."
    }
    return names
}

/**
 * Resolves `run.environment` and `.environmentFromHost` for `runDocker`. Fails if a name is in both; `container.environment` is baked in already.
 * The values travel in the `docker` process environment, so a name the `docker` CLI reads itself (`DOCKER_HOST`, …) is rejected.
 */
internal fun resolveRunEnvironment(
    environment: Map<String, String>,
    environmentFromHost: Map<String, String>,
    dockerClientEnvironment: Map<String, String> = emptyMap(),
    getenv: (String) -> String? = System::getenv,
): RunEnvironment {
    validateRunEnvironment(environment, environmentFromHost, dockerClientEnvironment)
    val hostValues = environmentFromHost.mapValues { (_, hostName) -> getenv(hostName) }
    return RunEnvironment(
        values = environment + hostValues.filterValues { it != null }.mapValues { it.value!! },
        missing = environmentFromHost.filterKeys { hostValues[it] == null },
    )
}

/** A `docker run` invocation whose arguments contain no environment values. */
internal data class DockerRun(
    val command: List<String>,
    /** Values handed to the `docker` process environment, referenced by name in [command]. */
    val environment: Map<String, String>,
)

/**
 * `docker run -e NAME` without `=value` reads the value from the `docker` CLI's own environment,
 * so values never show up in logs or `ps`. Variables baked into the image aren't repeated.
 */
internal fun dockerRunCommand(
    executable: String = "docker",
    name: String? = null,
    image: String,
    portMappings: List<String>,
    runEnvironment: Map<String, String>,
): DockerRun {
    val command = buildList {
        addAll(listOf(executable, "run", "--rm"))
        name?.let { addAll(listOf("--name", it)) }
        portMappings.forEach { addAll(listOf("-p", it)) }
        runEnvironment.keys.forEach { addAll(listOf("-e", it)) }
        add(image)
    }
    return DockerRun(command, runEnvironment)
}

/** The settings a build needs; task actions receive them separately so `Path`s can be declared as inputs or outputs. */
internal class JibSettingsValues(
    val from: BaseImageSettings,
    val to: TargetImageSettings,
    val application: ApplicationSettings,
    val container: ContainerSettings,
    val extraDirectories: ExtraDirectoriesSettings,
    val files: FilesSettings,
    val outputPaths: OutputPathsSettings? = null,
    val allowInsecureRegistries: Boolean,
)

internal fun JibSettingsValues.toBuild(
    runtimeClasspath: Classpath,
    jar: CompilationArtifact,
    classes: CompilationArtifact,
    resources: ModuleSources,
    directoryIndex: Path,
    moduleName: String,
    moduleVersion: String?,
    moduleJdkVersion: Int,
    moduleJavaRelease: Int?,
    outputDir: Path,
    overrides: JibOverrides? = parseJibOverrides(),
): JibBuild = toBuild(
    ModuleOutputs(runtimeClasspath.resolvedFiles, jar.artifact, classes.artifact, resources.sourceDirectories),
    readJibDirectory(directoryIndex),
    moduleName,
    moduleVersion,
    moduleJdkVersion,
    moduleJavaRelease,
    outputDir,
    overrides,
)

internal fun JibSettingsValues.toBuild(
    module: ModuleOutputs,
    defaultExtraDirectory: Path,
    moduleName: String,
    moduleVersion: String?,
    moduleJdkVersion: Int,
    moduleJavaRelease: Int?,
    outputDir: Path,
    overrides: JibOverrides? = parseJibOverrides(),
): JibBuild {
    val targetJavaVersion = moduleJavaRelease ?: moduleJdkVersion
    val resolvedFromImage = overrides?.fromImage ?: from.image
    val resolvedJavaVersion = overrides?.fromJavaVersion ?: from.javaVersion

    val fromImage = if (resolvedFromImage == null) {
        val imageJavaVersion = resolvedJavaVersion ?: moduleJdkVersion
        require(imageJavaVersion >= targetJavaVersion) {
            "You're trying to build an image with Java $imageJavaVersion while the module targets Java $targetJavaVersion. " +
                "Set 'from.javaVersion' to at least $targetJavaVersion or lower 'settings.jvm.release'."
        }
        defaultBaseImage(imageJavaVersion)
    } else {
        if (resolvedJavaVersion != null) {
            require(resolvedJavaVersion >= targetJavaVersion) {
                "You're trying to build an image with Java $resolvedJavaVersion while the module targets Java $targetJavaVersion. " +
                    "Set 'from.javaVersion' to at least $targetJavaVersion or lower 'settings.jvm.release'."
            }
        }
        resolvedFromImage
    }

    val fromOrigin = when {
        overrides?.fromImage != null -> "from JIB_OVERRIDES"
        overrides?.fromJavaVersion != null && from.image == null -> "from JIB_OVERRIDES"
        else -> null
    }

    val (rawPlatforms, platformsOrigin) = when {
        overrides?.fromPlatforms != null -> overrides.fromPlatforms to "from JIB_OVERRIDES"
        from.platforms.isNotEmpty() -> from.platforms.map { JibPlatform(it.os, it.architecture) } to null
        else -> emptyList<JibPlatform>() to null
    }
    val resolvedPlatforms = rawPlatforms.distinct().ifEmpty { listOf(JibPlatform("linux", "amd64")) }

    val (resolvedJvmFlags, jvmFlagsOrigin) = when {
        overrides?.applicationJvmFlags != null -> overrides.applicationJvmFlags to "JIB_OVERRIDES"
        application.jvmFlags.isNotEmpty() -> application.jvmFlags to "module.yaml"
        else -> emptyList<String>() to null
    }

    val resolvedAllowInsecureRegistries = overrides?.allowInsecureRegistries ?: allowInsecureRegistries

    val entrypointConfig = container.entrypoint
    val entrypointMode = entrypointConfig?.mode ?: EntrypointModeSetting.Generated
    val entrypointCommand = entrypointConfig?.command.orEmpty()

    when (entrypointMode) {
        EntrypointModeSetting.Generated -> {
            require(entrypointCommand.isEmpty()) {
                "Entrypoint 'command' is only allowed when entrypoint mode is 'custom', but mode is 'generated'"
            }
        }
        EntrypointModeSetting.Inherit -> {
            require(entrypointCommand.isEmpty()) {
                "Entrypoint 'command' is only allowed when entrypoint mode is 'custom', but mode is 'inherit'"
            }
        }
        EntrypointModeSetting.Custom -> {
            require(entrypointCommand.isNotEmpty()) {
                "Entrypoint mode 'custom' requires a non-empty 'command'"
            }
        }
    }

    if (entrypointMode != EntrypointModeSetting.Generated) {
        require(resolvedJvmFlags.isEmpty()) {
            "JVM flags ('application.jvmFlags') cannot be configured with entrypoint mode '${entrypointMode.name.lowercase()}'; use mode 'generated' or include JVM flags in the custom command"
        }
    }

    val resolvedExplicitToImage = overrides?.toImage ?: to.image
    val resolvedTags = overrides?.toTags ?: to.tags

    val toRef = targetReference(resolvedExplicitToImage, moduleName, moduleVersion)

    if (overrides?.fromImage != null && (from.auth != null || from.credHelper != null)) {
        requireSameRegistry("from", from.image ?: defaultBaseImage(moduleJdkVersion), fromImage)
    }
    if (overrides?.toImage != null && (to.auth != null || to.credHelper != null)) {
        requireSameRegistry("to", to.image ?: repositoryNameOf(moduleName), toRef)
    }

    val toOrigin = buildString {
        val imageOrigin = when {
            overrides?.toImage != null -> {
                if (hasTag(overrides.toImage)) "from JIB_OVERRIDES"
                else {
                    val tag = if (moduleVersion.isNullOrBlank()) "latest: no settings.publishing.version" else "tag from settings.publishing.version"
                    "name from JIB_OVERRIDES, $tag"
                }
            }
            else -> targetOrigin(to.image, moduleVersion)
        }
        if (imageOrigin != null) append(imageOrigin)
        if (overrides?.toTags != null) {
            if (isNotEmpty()) append(", ")
            append("tags from JIB_OVERRIDES")
        }
    }.takeIf { it.isNotEmpty() }

    val parsedFileRules = files.rules.mapIndexed { index, rule ->
        require(rule.pattern.isNotBlank()) { "files.rules[$index].pattern cannot be blank" }
        val permissions = rule.permissions?.let { octal ->
            require(octal.isNotBlank()) { "files.rules[$index].permissions cannot be blank" }
            try {
                FilePermissions.fromOctalString(octal)
            } catch (e: Exception) {
                throw IllegalArgumentException("Invalid octal permissions '$octal' in files.rules[$index].permissions", e)
            }
        }
        val ownership = rule.ownership?.let { own ->
            require(own.isNotBlank() && own.matches(Regex("^[a-zA-Z0-9_.-]+(:[a-zA-Z0-9_.-]+)?$"))) {
                "Invalid ownership syntax '$own' in files.rules[$index].ownership; expected 'UID:GID', 'user:group', 'UID', or 'user'"
            }
            own
        }
        val modificationTime = rule.modificationTime?.let { timeStr ->
            require(timeStr.isNotBlank()) { "files.rules[$index].modificationTime cannot be blank" }
            try {
                parseFilesModificationTime(timeStr)
            } catch (e: Exception) {
                throw IllegalArgumentException("Invalid modification time '$timeStr' in files.rules[$index].modificationTime", e)
            }
        }
        FileRule(rule.pattern, permissions, ownership, modificationTime)
    }

    try {
        parseFilesModificationTime(files.modificationTime)
    } catch (e: Exception) {
        throw IllegalArgumentException("Invalid files.modificationTime '${files.modificationTime}'", e)
    }

    val filesConfig = JibFilesConfig(
        modificationTime = files.modificationTime,
        rules = parsedFileRules,
    )

    val defaultOutputs = OutputPaths(outputDir)
    return JibBuild(
        module = module,
        targetJavaVersion = targetJavaVersion,
        from = JibImage(fromImage, credentials(from.auth, from.credHelper)),
        to = JibImage(toRef, credentials(to.auth, to.credHelper)),
        tags = resolvedTags,
        platforms = resolvedPlatforms,
        application = JibApplicationConfig(
            layout = application.layout,
            mode = application.mode,
            root = application.root,
            mainClass = application.mainClass,
            jvmFlags = resolvedJvmFlags,
            extraClasspath = application.extraClasspath,
        ),
        container = JibContainerConfig(
            args = container.args,
            entrypoint = JibEntrypoint(
                mode = when (entrypointMode) {
                    EntrypointModeSetting.Generated -> EntrypointMode.Generated
                    EntrypointModeSetting.Inherit -> EntrypointMode.Inherit
                    EntrypointModeSetting.Custom -> EntrypointMode.Custom
                },
                command = entrypointCommand,
            ),
            environment = container.environment,
            ports = container.ports,
            volumes = container.volumes,
            labels = container.labels,
            user = container.user,
            workingDirectory = container.workingDirectory,
            format = when (container.format) {
                ImageFormatSetting.Docker -> ImageFormat.Docker
                ImageFormatSetting.OCI -> ImageFormat.OCI
            },
            creationTime = container.creationTime,
        ),
        extraDirectories = extraDirectoriesOrDefault(
            extraDirectories.paths?.map { ExtraDirectory(it.from, it.into, it.includes, it.excludes) },
            defaultExtraDirectory,
        ),
        files = filesConfig,
        allowInsecureRegistries = resolvedAllowInsecureRegistries,
        workDir = outputDir,
        applicationCacheDir = moduleCacheDir(outputDir, moduleName),
        toOrigin = toOrigin,
        fromOrigin = fromOrigin,
        platformsOrigin = platformsOrigin,
        jvmFlagsOrigin = jvmFlagsOrigin,
        resolvedExplicitToImage = resolvedExplicitToImage,
        outputPaths = OutputPaths(
            digest = outputPaths?.digest ?: defaultOutputs.digest,
            imageId = outputPaths?.imageId ?: defaultOutputs.imageId,
            imageJson = outputPaths?.imageJson ?: defaultOutputs.imageJson,
        ),
    )
}

private fun requireSameRegistry(side: String, configured: String, resolved: String) {
    val original = ImageReference.parse(configured).registry
    val target = ImageReference.parse(resolved).registry
    require(original.equals(target, ignoreCase = true)) {
        "JIB_OVERRIDES cannot change '$side.image' from registry '$original' to '$target' with explicit credentials. " +
            "Use the same registry or remove '$side.auth' or '$side.credHelper' to use Docker's registry-specific credentials."
    }
}

private fun credentials(auth: AuthSettings?, credHelper: CredHelperSettings?) = RegistryCredentials(
    username = auth?.username,
    passwordFromHost = auth?.passwordFromHost,
    credHelper = credHelper?.helper,
    credHelperEnvironment = credHelper?.environment.orEmpty(),
)
