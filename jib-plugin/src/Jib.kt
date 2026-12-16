package io.ktor.toolchain.jib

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
    build.containerize(JibTarget.DockerDaemon(dockerClient.executable, dockerClient.environment))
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
    requirePushTarget(to.image, moduleName, "to.image")
    build.containerize(JibTarget.Registry)
}

/** `imageConfig`: prints the resolved image configuration. Needs neither Docker nor network access. */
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
    allowInsecureRegistries: Boolean,
    moduleName: String,
    moduleVersion: String?,
    moduleJdkVersion: Int,
    moduleJavaRelease: Int?,
    @Output outputDir: Path,
) {
    val build = JibSettingsValues(from, to, application, container, extraDirectories, files, allowInsecureRegistries = allowInsecureRegistries)
        .toBuild(runtimeClasspath, jar, classes, resources, directoryIndex, moduleName, moduleVersion, moduleJdkVersion, moduleJavaRelease, outputDir)
    println(build.describeConfig())
    if (to.image == null) println("Note: 'publishImage' needs 'to.image'; the other tasks use the reference above.")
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
): JibBuild = toBuild(
    ModuleOutputs(runtimeClasspath.resolvedFiles, jar.artifact, classes.artifact, resources.sourceDirectories),
    readJibDirectory(directoryIndex),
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
    val imageJavaVersion = from.javaVersion ?: moduleJdkVersion
    if (from.image == null || from.javaVersion != null) {
        require(imageJavaVersion >= targetJavaVersion) {
            "You're trying to build an image with Java $imageJavaVersion while the module targets Java $targetJavaVersion. " +
                "Set 'from.javaVersion' to at least $targetJavaVersion or lower 'settings.jvm.release'."
        }
    }
    val fromImage = from.image ?: defaultBaseImage(imageJavaVersion)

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

    val toRef = targetReference(to.image, moduleName, moduleVersion)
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
        tags = to.tags,
        platforms = from.platforms.map { JibPlatform(it.os, it.architecture) }.distinct()
            .ifEmpty { listOf(JibPlatform("linux", "amd64")) },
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
            creationTime = container.creationTime,
        ),
        extraDirectories = extraDirectoriesOrDefault(
            extraDirectories.paths?.map { ExtraDirectory(it.from, it.into, it.includes, it.excludes) },
            defaultExtraDirectory,
        ),
        files = filesConfig,
        allowInsecureRegistries = allowInsecureRegistries,
        workDir = outputDir,
        applicationCacheDir = moduleCacheDir(outputDir, moduleName),
        outputPaths = OutputPaths(
            digest = outputPaths?.digest ?: defaultOutputs.digest,
            imageId = outputPaths?.imageId ?: defaultOutputs.imageId,
            imageJson = outputPaths?.imageJson ?: defaultOutputs.imageJson,
        ),
    )
}

private fun credentials(auth: AuthSettings?, credHelper: CredHelperSettings?) = RegistryCredentials(
    username = auth?.username,
    passwordFromHost = auth?.passwordFromHost,
    credHelper = credHelper?.helper,
    credHelperEnvironment = credHelper?.environment.orEmpty(),
)
