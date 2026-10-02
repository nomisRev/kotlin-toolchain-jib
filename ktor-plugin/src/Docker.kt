package io.ktor.toolchain

import io.ktor.toolchain.jib.JibBuild
import io.ktor.toolchain.jib.JibContainerConfig
import io.ktor.toolchain.jib.JibImage
import io.ktor.toolchain.jib.JibTarget
import io.ktor.toolchain.jib.ModuleOutputs
import io.ktor.toolchain.jib.RegistryCredentials
import io.ktor.toolchain.jib.containerize
import io.ktor.toolchain.jib.defaultBaseImage
import org.jetbrains.amper.plugins.Classpath
import org.jetbrains.amper.plugins.CompilationArtifact
import org.jetbrains.amper.plugins.ExecutionAvoidance
import org.jetbrains.amper.plugins.Input
import org.jetbrains.amper.plugins.ModuleSources
import org.jetbrains.amper.plugins.Output
import org.jetbrains.amper.plugins.TaskAction
import java.nio.file.Path

/** `buildImage`: builds the image into `<outputDir>/jib-image.tar`. */
@TaskAction
fun buildImage(
    @Input runtimeClasspath: Classpath,
    @Input jar: CompilationArtifact,
    @Input classes: CompilationArtifact,
    @Input resources: ModuleSources,
    docker: DockerSettings,
    moduleJdkVersion: Int,
    moduleJavaRelease: Int?,
    @Output outputDir: Path,
) {
    docker.toBuild(ModuleOutputs(runtimeClasspath.resolvedFiles, jar.artifact, classes.artifact, resources.sourceDirectories), moduleJdkVersion, moduleJavaRelease, outputDir)
        .containerize(JibTarget.Tar(outputDir.resolve("jib-image.tar")))
}

/** `publishImageToLocalRegistry`: builds the image into the local Docker daemon. */
@TaskAction(executionAvoidance = ExecutionAvoidance.Disabled)
fun publishImageToLocalRegistry(
    @Input runtimeClasspath: Classpath,
    @Input jar: CompilationArtifact,
    @Input classes: CompilationArtifact,
    @Input resources: ModuleSources,
    docker: DockerSettings,
    moduleJdkVersion: Int,
    moduleJavaRelease: Int?,
    @Output outputDir: Path,
) {
    docker.toBuild(ModuleOutputs(runtimeClasspath.resolvedFiles, jar.artifact, classes.artifact, resources.sourceDirectories), moduleJdkVersion, moduleJavaRelease, outputDir)
        .containerize(JibTarget.DockerDaemon())
}

/** `publishImage`: builds the image and pushes it to `docker.externalRegistry`. */
@TaskAction(executionAvoidance = ExecutionAvoidance.Disabled)
fun publishImage(
    @Input runtimeClasspath: Classpath,
    @Input jar: CompilationArtifact,
    @Input classes: CompilationArtifact,
    @Input resources: ModuleSources,
    docker: DockerSettings,
    moduleJdkVersion: Int,
    moduleJavaRelease: Int?,
    @Output outputDir: Path,
) {
    val registry = requireNotNull(docker.externalRegistry) {
        "'publishImage' requires 'docker.externalRegistry' in the ktor-plugin settings"
    }
    val image = listOfNotNull(registry.hostname, registry.namespace, registry.project).joinToString("/")
    docker.toBuild(ModuleOutputs(runtimeClasspath.resolvedFiles, jar.artifact, classes.artifact, resources.sourceDirectories), moduleJdkVersion, moduleJavaRelease, outputDir)
        .copy(to = JibImage(image, RegistryCredentials(registry.username, registry.passwordFromHost, registry.credHelper)))
        .containerize(JibTarget.Registry)
}

/** `runDocker`: builds the image into the local Docker daemon and runs it with `docker run`. */
@TaskAction(executionAvoidance = ExecutionAvoidance.Disabled)
fun runDocker(
    @Input runtimeClasspath: Classpath,
    @Input jar: CompilationArtifact,
    @Input classes: CompilationArtifact,
    @Input resources: ModuleSources,
    docker: DockerSettings,
    moduleJdkVersion: Int,
    moduleJavaRelease: Int?,
    @Output outputDir: Path,
) {
    val environment = resolveRunEnvironment(docker.environment.run, docker.environment.host)

    docker.toBuild(ModuleOutputs(runtimeClasspath.resolvedFiles, jar.artifact, classes.artifact, resources.sourceDirectories), moduleJdkVersion, moduleJavaRelease, outputDir)
        .containerize(JibTarget.DockerDaemon())

    if (environment.missing.isNotEmpty()) {
        println("Warning: not set on this machine, so not passed to the container: ${environment.missing.entries.joinToString { (container, host) -> "$host (for $container)" }}")
    }

    val run = dockerRunCommand(
        image = "${docker.localImageName}:${docker.imageTag}",
        portMappings = docker.portMappings.map { "${it.outsideDocker}:${it.insideDocker ?: it.outsideDocker}/${it.protocol.name.lowercase()}" }
            .ifEmpty { listOf("8080:8080/tcp") },
        runEnvironment = environment.values,
    )
    println(run.command.joinToString(" ")) // safe: names only
    val process = ProcessBuilder(run.command).inheritIO()
    process.environment().putAll(run.environment)
    val exitCode = process.start().waitFor()
    check(exitCode == 0) { "'docker run' exited with code $exitCode" }
}

internal data class RunEnvironment(
    /** Container name to value, ready for [dockerRunCommand]. */
    val values: Map<String, String>,
    /** Host entries whose host variable isn't set: container name to host name. Reported as a warning. */
    val missing: Map<String, String>,
)

/** Resolves `docker.environment.run` and `.host` for `runDocker`. Fails if a name is in both; `image` entries are baked in already. */
internal fun resolveRunEnvironment(
    run: Map<String, String>,
    host: Map<String, String>,
    getenv: (String) -> String? = System::getenv,
): RunEnvironment {
    val inBoth = run.keys intersect host.keys
    require(inBoth.isEmpty()) {
        "${inBoth.joinToString()} set in both 'docker.environment.run' and 'docker.environment.host'; a container variable can come from only one of them"
    }
    val hostValues = host.mapValues { (_, hostName) -> getenv(hostName) }
    return RunEnvironment(
        values = run + hostValues.filterValues { it != null }.mapValues { it.value!! },
        missing = host.filterKeys { hostValues[it] == null },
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
    image: String,
    portMappings: List<String>,
    runEnvironment: Map<String, String>,
): DockerRun {
    val command = buildList {
        addAll(listOf("docker", "run", "--rm"))
        portMappings.forEach { addAll(listOf("-p", it)) }
        runEnvironment.keys.forEach { addAll(listOf("-e", it)) }
        add(image)
    }
    return DockerRun(command, runEnvironment)
}

internal fun DockerSettings.toBuild(
    module: ModuleOutputs,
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
    return JibBuild(
        module = module,
        targetJavaVersion = targetJavaVersion,
        from = JibImage(customBaseImage ?: defaultBaseImage(imageJreVersion)),
        to = JibImage(localImageName),
        tags = listOf(imageTag),
        platforms = platforms.map { platform ->
            val (os, architecture) = platform.split("/", limit = 2).takeIf { it.size == 2 }
                ?: error("Invalid platform '$platform' in 'docker.platforms', expected '<os>/<architecture>' such as 'linux/arm64'")
            os to architecture
        },
        container = JibContainerConfig(environment = environment.image),
        allowInsecureRegistries = allowInsecureRegistries,
        workDir = outputDir,
    )
}
