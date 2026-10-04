package io.ktor.toolchain

import com.google.cloud.tools.jib.api.buildplan.ImageFormat
import io.ktor.toolchain.jib.ExtraDirectory
import io.ktor.toolchain.jib.JibBuild
import io.ktor.toolchain.jib.JibContainerConfig
import io.ktor.toolchain.jib.JibImage
import io.ktor.toolchain.jib.JibTarget
import io.ktor.toolchain.jib.ModuleOutputs
import io.ktor.toolchain.jib.OutputPaths
import io.ktor.toolchain.jib.RegistryCredentials
import io.ktor.toolchain.jib.containerize
import io.ktor.toolchain.jib.defaultBaseImage
import io.ktor.toolchain.jib.describeConfig
import io.ktor.toolchain.jib.extraDirectoriesOrDefault
import io.ktor.toolchain.jib.moduleCacheDir
import io.ktor.toolchain.jib.repositoryNameOf
import io.ktor.toolchain.jib.requirePushTarget
import io.ktor.toolchain.jib.targetOrigin
import io.ktor.toolchain.jib.targetReference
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
    jreVersion: Int?,
    from: BaseImageSettings,
    to: TargetImageSettings,
    container: ContainerSettings,
    @Input extraDirectories: ExtraDirectoriesSettings,
    @Output outputPaths: OutputPathsSettings,
    allowInsecureRegistries: Boolean,
    containerizingMode: ContainerizingModeSetting,
    moduleName: String,
    moduleVersion: String?,
    moduleJdkVersion: Int,
    moduleJavaRelease: Int?,
    @Output outputDir: Path,
) {
    ImageSettingsValues(jreVersion, from, to, container, extraDirectories, outputPaths, allowInsecureRegistries, containerizingMode)
        .toBuild(runtimeClasspath, jar, classes, resources, extraDirectory, moduleName, moduleVersion, moduleJdkVersion, moduleJavaRelease, outputDir)
        .containerize(JibTarget.Tar(outputPaths.tar ?: outputDir.resolve("jib-image.tar")))
}

/** `publishImageToLocalRegistry` (also `loadImage`): builds the image into the local Docker daemon. No registry is involved. */
@TaskAction(executionAvoidance = ExecutionAvoidance.Disabled)
fun publishImageToLocalRegistry(
    @Input runtimeClasspath: Classpath,
    @Input jar: CompilationArtifact,
    @Input classes: CompilationArtifact,
    @Input resources: ModuleSources,
    @Input extraDirectory: Path,
    jreVersion: Int?,
    from: BaseImageSettings,
    to: TargetImageSettings,
    container: ContainerSettings,
    @Input extraDirectories: ExtraDirectoriesSettings,
    dockerClient: DockerClientSettings,
    @Output outputPaths: OutputPathsSettings,
    allowInsecureRegistries: Boolean,
    containerizingMode: ContainerizingModeSetting,
    moduleName: String,
    moduleVersion: String?,
    moduleJdkVersion: Int,
    moduleJavaRelease: Int?,
    @Output outputDir: Path,
) {
    ImageSettingsValues(jreVersion, from, to, container, extraDirectories, outputPaths, allowInsecureRegistries, containerizingMode)
        .toBuild(runtimeClasspath, jar, classes, resources, extraDirectory, moduleName, moduleVersion, moduleJdkVersion, moduleJavaRelease, outputDir)
        .containerize(JibTarget.DockerDaemon(dockerClient.executable, dockerClient.environment), nextStep = "./kotlin do runDocker")
}

/** `publishImage`: builds the image and pushes it to `docker.to.image`, which is required. */
@TaskAction(executionAvoidance = ExecutionAvoidance.Disabled)
fun publishImage(
    @Input runtimeClasspath: Classpath,
    @Input jar: CompilationArtifact,
    @Input classes: CompilationArtifact,
    @Input resources: ModuleSources,
    @Input extraDirectory: Path,
    jreVersion: Int?,
    from: BaseImageSettings,
    to: TargetImageSettings,
    container: ContainerSettings,
    @Input extraDirectories: ExtraDirectoriesSettings,
    @Output outputPaths: OutputPathsSettings,
    allowInsecureRegistries: Boolean,
    containerizingMode: ContainerizingModeSetting,
    moduleName: String,
    moduleVersion: String?,
    moduleJdkVersion: Int,
    moduleJavaRelease: Int?,
    @Output outputDir: Path,
) {
    requirePushTarget(to.image, moduleName, "docker.to.image")
    ImageSettingsValues(jreVersion, from, to, container, extraDirectories, outputPaths, allowInsecureRegistries, containerizingMode)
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
    jreVersion: Int?,
    from: BaseImageSettings,
    to: TargetImageSettings,
    container: ContainerSettings,
    @Input extraDirectories: ExtraDirectoriesSettings,
    dockerClient: DockerClientSettings,
    @Output outputPaths: OutputPathsSettings,
    allowInsecureRegistries: Boolean,
    containerizingMode: ContainerizingModeSetting,
    run: RunSettings,
    moduleName: String,
    moduleVersion: String?,
    moduleJdkVersion: Int,
    moduleJavaRelease: Int?,
    @Output outputDir: Path,
) {
    val environment = resolveRunEnvironment(run.environment, run.environmentFromHost, dockerClient.environment)

    val build = ImageSettingsValues(jreVersion, from, to, container, extraDirectories, outputPaths, allowInsecureRegistries, containerizingMode)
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
    jreVersion: Int?,
    from: BaseImageSettings,
    to: TargetImageSettings,
    container: ContainerSettings,
    @Input extraDirectories: ExtraDirectoriesSettings,
    dockerClient: DockerClientSettings,
    @Output outputPaths: OutputPathsSettings,
    allowInsecureRegistries: Boolean,
    containerizingMode: ContainerizingModeSetting,
    run: RunSettings,
    moduleName: String,
    moduleVersion: String?,
    moduleJdkVersion: Int,
    moduleJavaRelease: Int?,
    @Output outputDir: Path,
) {
    val build = ImageSettingsValues(jreVersion, from, to, container, extraDirectories, outputPaths, allowInsecureRegistries, containerizingMode)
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
    if (to.image == null) println("Note: 'publishImage' needs 'docker.to.image'; the other tasks use the reference above.")
}

internal data class RunEnvironment(
    /** Container name to value, ready for [dockerRunCommand]. */
    val values: Map<String, String>,
    /** Host entries whose host variable isn't set: container name to host name. Reported as a warning. */
    val missing: Map<String, String>,
)

/** `docker.run.ports`: unset publishes `8080:8080`, like the Ktor Gradle plugin; `[]` publishes nothing. */
internal fun runPorts(ports: List<String>?): List<String> = ports ?: listOf("8080:8080")

/**
 * Resolves `docker.run.environment` and `.environmentFromHost` for `runDocker`. Fails if a name is in both; `container.environment` is baked in already.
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
        "${inBoth.joinToString()} set in both 'docker.run.environment' and 'docker.run.environmentFromHost'; a container variable can come from only one of them"
    }
    val clashing = (environment.keys + environmentFromHost.keys).filter { it.startsWith("DOCKER_") || it in dockerClientEnvironment }
    require(clashing.isEmpty()) {
        "${clashing.joinToString()} in 'docker.run' would also configure the docker CLI that runs the container. " +
            "Rename the variable for the container, or set it with 'docker.container.environment'."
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

/** The image settings a build needs; task actions receive them separately so `Path`s can be declared as inputs or outputs. */
internal class ImageSettingsValues(
    val jreVersion: Int?,
    val from: BaseImageSettings,
    val to: TargetImageSettings,
    val container: ContainerSettings,
    val extraDirectories: ExtraDirectoriesSettings,
    val outputPaths: OutputPathsSettings,
    val allowInsecureRegistries: Boolean,
    val containerizingMode: ContainerizingModeSetting,
)

/** Field for field like jib-plugin's `JibSettingsValues.toBuild`, plus the Ktor Gradle plugin's `jreVersion` and its Java check. */
internal fun ImageSettingsValues.toBuild(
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
    defaultExtraDirectory, moduleName, moduleVersion, moduleJdkVersion, moduleJavaRelease, outputDir,
)

internal fun ImageSettingsValues.toBuild(
    module: ModuleOutputs,
    defaultExtraDirectory: Path,
    moduleName: String,
    moduleVersion: String?,
    moduleJdkVersion: Int,
    moduleJavaRelease: Int?,
    outputDir: Path,
): JibBuild {
    val imageJreVersion = jreVersion ?: moduleJdkVersion
    val targetJavaVersion = moduleJavaRelease ?: moduleJdkVersion
    require(imageJreVersion >= targetJavaVersion) {
        "You're trying to build an image with JRE $imageJreVersion while the module targets Java $targetJavaVersion. " +
            "Set 'docker.jreVersion' to at least $targetJavaVersion or lower 'settings.jvm.release'."
    }
    val defaultOutputs = OutputPaths(outputDir)
    return JibBuild(
        module = module,
        targetJavaVersion = targetJavaVersion,
        from = JibImage(from.image ?: defaultBaseImage(imageJreVersion), credentials(from.auth, from.credHelper)),
        to = JibImage(targetReference(to.image, moduleName, moduleVersion), credentials(to.auth, to.credHelper)),
        tags = to.tags,
        platforms = from.platforms.map { it.os to it.architecture },
        container = JibContainerConfig(
            mainClass = container.mainClass,
            jvmFlags = container.jvmFlags,
            args = container.args,
            entrypoint = container.entrypoint,
            environment = container.environment,
            extraClasspath = container.extraClasspath,
            expandClasspathDependencies = container.expandClasspathDependencies,
            ports = container.ports,
            volumes = container.volumes,
            labels = container.labels,
            appRoot = container.appRoot,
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
        packaged = containerizingMode == ContainerizingModeSetting.Packaged,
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
