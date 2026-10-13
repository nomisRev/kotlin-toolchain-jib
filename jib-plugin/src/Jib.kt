package io.ktor.toolchain.jib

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
@TaskAction
fun buildImage(
    @Input runtimeClasspath: Classpath,
    @Input jar: CompilationArtifact,
    @Input classes: CompilationArtifact,
    @Input resources: ModuleSources,
    @Input extraDirectory: Path,
    from: BaseImageSettings,
    to: TargetImageSettings,
    application: ApplicationSettings,
    container: ContainerSettings,
    @Input extraDirectories: ExtraDirectoriesSettings,
    @Output outputPaths: OutputPathsSettings,
    allowInsecureRegistries: Boolean,
    moduleName: String,
    moduleVersion: String?,
    moduleJdkVersion: Int,
    moduleJavaRelease: Int?,
    @Output outputDir: Path,
) {
    JibSettingsValues(from, to, application, container, extraDirectories, outputPaths, allowInsecureRegistries)
        .toBuild(runtimeClasspath, jar, classes, resources, extraDirectory, moduleName, moduleVersion, moduleJdkVersion, moduleJavaRelease, outputDir)
        .containerize(JibTarget.Tar(outputPaths.tar ?: outputDir.resolve("jib-image.tar")))
}

/** `loadImage`: builds the image into the configured local Docker daemon. */
@TaskAction(executionAvoidance = ExecutionAvoidance.Disabled)
fun loadImage(
    @Input runtimeClasspath: Classpath,
    @Input jar: CompilationArtifact,
    @Input classes: CompilationArtifact,
    @Input resources: ModuleSources,
    @Input extraDirectory: Path,
    from: BaseImageSettings,
    to: TargetImageSettings,
    application: ApplicationSettings,
    container: ContainerSettings,
    @Input extraDirectories: ExtraDirectoriesSettings,
    dockerClient: DockerClientSettings,
    @Output outputPaths: OutputPathsSettings,
    allowInsecureRegistries: Boolean,
    moduleName: String,
    moduleVersion: String?,
    moduleJdkVersion: Int,
    moduleJavaRelease: Int?,
    @Output outputDir: Path,
) {
    JibSettingsValues(from, to, application, container, extraDirectories, outputPaths, allowInsecureRegistries)
        .toBuild(runtimeClasspath, jar, classes, resources, extraDirectory, moduleName, moduleVersion, moduleJdkVersion, moduleJavaRelease, outputDir)
        .containerize(JibTarget.DockerDaemon(dockerClient.executable, dockerClient.environment), nextStep = "./kotlin do runDocker")
}

/** `publishImage`: builds the image and pushes it to `to.image`, which is required. */
@TaskAction(executionAvoidance = ExecutionAvoidance.Disabled)
fun publishImage(
    @Input runtimeClasspath: Classpath,
    @Input jar: CompilationArtifact,
    @Input classes: CompilationArtifact,
    @Input resources: ModuleSources,
    @Input extraDirectory: Path,
    from: BaseImageSettings,
    to: TargetImageSettings,
    application: ApplicationSettings,
    container: ContainerSettings,
    @Input extraDirectories: ExtraDirectoriesSettings,
    @Output outputPaths: OutputPathsSettings,
    allowInsecureRegistries: Boolean,
    moduleName: String,
    moduleVersion: String?,
    moduleJdkVersion: Int,
    moduleJavaRelease: Int?,
    @Output outputDir: Path,
) {
    requirePushTarget(to.image, moduleName, "to.image")
    JibSettingsValues(from, to, application, container, extraDirectories, outputPaths, allowInsecureRegistries)
        .toBuild(runtimeClasspath, jar, classes, resources, extraDirectory, moduleName, moduleVersion, moduleJdkVersion, moduleJavaRelease, outputDir)
        .containerize(JibTarget.Registry)
}

/** `runDocker`: builds the image into the local Docker daemon and runs it with `docker run`. */
@TaskAction(executionAvoidance = ExecutionAvoidance.Disabled)
fun runDocker(
    @Input runtimeClasspath: Classpath,
    @Input jar: CompilationArtifact,
    @Input classes: CompilationArtifact,
    @Input resources: ModuleSources,
    @Input extraDirectory: Path,
    from: BaseImageSettings,
    to: TargetImageSettings,
    application: ApplicationSettings,
    container: ContainerSettings,
    @Input extraDirectories: ExtraDirectoriesSettings,
    dockerClient: DockerClientSettings,
    @Output outputPaths: OutputPathsSettings,
    allowInsecureRegistries: Boolean,
    run: RunSettings,
    moduleName: String,
    moduleVersion: String?,
    moduleJdkVersion: Int,
    moduleJavaRelease: Int?,
    @Output outputDir: Path,
) {
    val environment = resolveRunEnvironment(run.environment, run.environmentFromHost, dockerClient.environment)

    val build = JibSettingsValues(from, to, application, container, extraDirectories, outputPaths, allowInsecureRegistries)
        .toBuild(runtimeClasspath, jar, classes, resources, extraDirectory, moduleName, moduleVersion, moduleJdkVersion, moduleJavaRelease, outputDir)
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
    @Input extraDirectory: Path,
    from: BaseImageSettings,
    to: TargetImageSettings,
    application: ApplicationSettings,
    container: ContainerSettings,
    @Input extraDirectories: ExtraDirectoriesSettings,
    dockerClient: DockerClientSettings,
    @Output outputPaths: OutputPathsSettings,
    allowInsecureRegistries: Boolean,
    run: RunSettings,
    moduleName: String,
    moduleVersion: String?,
    moduleJdkVersion: Int,
    moduleJavaRelease: Int?,
    @Output outputDir: Path,
) {
    val build = JibSettingsValues(from, to, application, container, extraDirectories, outputPaths, allowInsecureRegistries)
        .toBuild(runtimeClasspath, jar, classes, resources, extraDirectory, moduleName, moduleVersion, moduleJdkVersion, moduleJavaRelease, outputDir)
    println(build.describeConfig())
    val runCommand = dockerRunCommand(
        executable = dockerClient.executable ?: "docker",
        name = repositoryNameOf(moduleName),
        image = build.to.reference,
        portMappings = runPorts(run.ports),
        runEnvironment = (run.environment.keys + run.environmentFromHost.keys).associateWith { "" }, // names only
    )
    println("runDocker  ${runCommand.command.joinToString(" ")}")
    if (to.image == null) println("Note: 'publishImage' needs 'to.image'; the other tasks use the reference above.")
}

internal data class RunEnvironment(
    /** Container name to value, ready for [dockerRunCommand]. */
    val values: Map<String, String>,
    /** Host entries whose host variable isn't set: container name to host name. Reported as a warning. */
    val missing: Map<String, String>,
)

/** `run.ports`: unset publishes `8080:8080`; `[]` publishes nothing. */
internal fun runPorts(ports: List<String>?): List<String> = ports ?: listOf("8080:8080")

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
    val inBoth = environment.keys intersect environmentFromHost.keys
    require(inBoth.isEmpty()) {
        "${inBoth.joinToString()} set in both 'run.environment' and 'run.environmentFromHost'; a container variable can come from only one of them"
    }
    val clashing = (environment.keys + environmentFromHost.keys).filter { it.startsWith("DOCKER_") || it in dockerClientEnvironment }
    require(clashing.isEmpty()) {
        "${clashing.joinToString()} in 'run' would also configure the docker CLI that runs the container. " +
            "Rename the variable for the container, or set it with 'container.environment'."
    }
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
    val outputPaths: OutputPathsSettings,
    val allowInsecureRegistries: Boolean,
)

internal fun JibSettingsValues.toBuild(
    runtimeClasspath: Classpath,
    jar: CompilationArtifact,
    classes: CompilationArtifact,
    resources: ModuleSources,
    defaultExtraDirectory: Path,
    moduleName: String,
    moduleVersion: String?,
    moduleJdkVersion: Int,
    moduleJavaRelease: Int?,
    outputDir: Path,
): JibBuild = toBuild(
    ModuleOutputs(runtimeClasspath.resolvedFiles, jar.artifact, classes.artifact, resources.sourceDirectories),
    defaultExtraDirectory,
    moduleName,
    moduleVersion,
    moduleJdkVersion,
    moduleJavaRelease,
    outputDir,
)

internal fun JibSettingsValues.toBuild(
    module: ModuleOutputs,
    defaultExtraDirectory: Path,
    moduleName: String,
    moduleVersion: String?,
    moduleJdkVersion: Int,
    moduleJavaRelease: Int?,
    outputDir: Path,
): JibBuild {
    val targetJavaVersion = moduleJavaRelease ?: moduleJdkVersion
    val fromImage = if (from.image == null) {
        val imageJavaVersion = from.javaVersion ?: moduleJdkVersion
        require(imageJavaVersion >= targetJavaVersion) {
            "You're trying to build an image with Java $imageJavaVersion while the module targets Java $targetJavaVersion. " +
                "Set 'from.javaVersion' to at least $targetJavaVersion or lower 'settings.jvm.release'."
        }
        defaultBaseImage(imageJavaVersion)
    } else {
        val declaredJavaVersion = from.javaVersion
        if (declaredJavaVersion != null) {
            require(declaredJavaVersion >= targetJavaVersion) {
                "You're trying to build an image with Java $declaredJavaVersion while the module targets Java $targetJavaVersion. " +
                    "Set 'from.javaVersion' to at least $targetJavaVersion or lower 'settings.jvm.release'."
            }
        }
        from.image!!
    }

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
        require(application.jvmFlags.isEmpty()) {
            "JVM flags ('application.jvmFlags') cannot be configured with entrypoint mode '${entrypointMode.name.lowercase()}'; use mode 'generated' or include JVM flags in the custom command"
        }
    }

    val defaultOutputs = OutputPaths(outputDir)
    return JibBuild(
        module = module,
        targetJavaVersion = targetJavaVersion,
        from = JibImage(fromImage, credentials(from.auth, from.credHelper)),
        to = JibImage(targetReference(to.image, moduleName, moduleVersion), credentials(to.auth, to.credHelper)),
        tags = to.tags,
        platforms = from.platforms.map { it.os to it.architecture },
        application = JibApplicationConfig(
            layout = application.layout,
            mode = application.mode,
            root = application.root,
            mainClass = application.mainClass,
            jvmFlags = application.jvmFlags,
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
            filesModificationTime = container.filesModificationTime,
            creationTime = container.creationTime,
        ),
        extraDirectories = extraDirectoriesOrDefault(
            extraDirectories.paths?.map { ExtraDirectory(it.from, it.into, it.includes, it.excludes) },
            defaultExtraDirectory,
        ),
        permissions = extraDirectories.permissions,
        allowInsecureRegistries = allowInsecureRegistries,
        workDir = outputDir,
        applicationCacheDir = moduleCacheDir(outputDir, moduleName),
        toOrigin = targetOrigin(to.image, moduleVersion),
        outputPaths = OutputPaths(
            digest = outputPaths.digest ?: defaultOutputs.digest,
            imageId = outputPaths.imageId ?: defaultOutputs.imageId,
            imageJson = outputPaths.imageJson ?: defaultOutputs.imageJson,
        ),
    )
}

private fun credentials(auth: AuthSettings?, credHelper: CredHelperSettings?) = RegistryCredentials(
    username = auth?.username,
    passwordFromHost = auth?.passwordFromHost,
    credHelper = credHelper?.helper,
    credHelperEnvironment = credHelper?.environment.orEmpty(),
)
