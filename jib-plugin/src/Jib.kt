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

/** `jib`: builds the image and pushes it to `to.image`, which is required. Always runs, like `gradle jib`. */
@TaskAction(executionAvoidance = ExecutionAvoidance.Disabled)
fun jib(
    @Input runtimeClasspath: Classpath,
    @Input jar: CompilationArtifact,
    @Input classes: CompilationArtifact,
    @Input resources: ModuleSources,
    @Input extraDirectory: Path,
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
    requirePushTarget(to.image, moduleName, "to.image")
    JibSettingsValues(from, to, container, extraDirectories, outputPaths, allowInsecureRegistries, containerizingMode)
        .toBuild(runtimeClasspath, jar, classes, resources, extraDirectory, moduleName, moduleVersion, moduleJdkVersion, moduleJavaRelease, outputDir)
        .containerize(JibTarget.Registry)
}

/** `jibDockerBuild`: builds the image into the local Docker daemon. Always runs, like `gradle jibDockerBuild`. */
@TaskAction(executionAvoidance = ExecutionAvoidance.Disabled)
fun jibDockerBuild(
    @Input runtimeClasspath: Classpath,
    @Input jar: CompilationArtifact,
    @Input classes: CompilationArtifact,
    @Input resources: ModuleSources,
    @Input extraDirectory: Path,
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
    JibSettingsValues(from, to, container, extraDirectories, outputPaths, allowInsecureRegistries, containerizingMode)
        .toBuild(runtimeClasspath, jar, classes, resources, extraDirectory, moduleName, moduleVersion, moduleJdkVersion, moduleJavaRelease, outputDir)
        .containerize(JibTarget.DockerDaemon(dockerClient.executable, dockerClient.environment))
}

/** `jibBuildTar`: builds the image into a tarball, by default `<outputDir>/jib-image.tar`. */
@TaskAction
fun jibBuildTar(
    @Input runtimeClasspath: Classpath,
    @Input jar: CompilationArtifact,
    @Input classes: CompilationArtifact,
    @Input resources: ModuleSources,
    @Input extraDirectory: Path,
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
    JibSettingsValues(from, to, container, extraDirectories, outputPaths, allowInsecureRegistries, containerizingMode)
        .toBuild(runtimeClasspath, jar, classes, resources, extraDirectory, moduleName, moduleVersion, moduleJdkVersion, moduleJavaRelease, outputDir)
        .containerize(JibTarget.Tar(outputPaths.tar ?: outputDir.resolve("jib-image.tar")))
}

/** `jibConfig`: prints the resolved image configuration. Needs neither Docker nor network access. */
@TaskAction(executionAvoidance = ExecutionAvoidance.Disabled)
fun jibConfig(
    @Input runtimeClasspath: Classpath,
    @Input jar: CompilationArtifact,
    @Input classes: CompilationArtifact,
    @Input resources: ModuleSources,
    @Input extraDirectory: Path,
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
    val build = JibSettingsValues(from, to, container, extraDirectories, outputPaths, allowInsecureRegistries, containerizingMode)
        .toBuild(runtimeClasspath, jar, classes, resources, extraDirectory, moduleName, moduleVersion, moduleJdkVersion, moduleJavaRelease, outputDir)
    println(build.describeConfig())
    if (to.image == null) println("Note: 'jib' needs 'to.image' to push; 'jibDockerBuild' and 'jibBuildTar' use the reference above.")
}

/** The settings a build needs; task actions receive them separately so `Path`s can be declared as inputs or outputs. */
internal class JibSettingsValues(
    val from: BaseImageSettings,
    val to: TargetImageSettings,
    val container: ContainerSettings,
    val extraDirectories: ExtraDirectoriesSettings,
    val outputPaths: OutputPathsSettings,
    val allowInsecureRegistries: Boolean,
    val containerizingMode: ContainerizingModeSetting,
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
): JibBuild {
    val defaultOutputs = OutputPaths(outputDir)
    return JibBuild(
        module = ModuleOutputs(
            runtimeClasspath = runtimeClasspath.resolvedFiles,
            jar = jar.artifact,
            classes = classes.artifact,
            resourceDirectories = resources.sourceDirectories,
        ),
        targetJavaVersion = moduleJavaRelease ?: moduleJdkVersion,
        from = JibImage(from.image ?: defaultBaseImage(moduleJdkVersion), credentials(from.auth, from.credHelper)),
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
