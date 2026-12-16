package io.ktor.toolchain.jib

import org.jetbrains.amper.plugins.Classpath
import org.jetbrains.amper.plugins.CompilationArtifact
import org.jetbrains.amper.plugins.Configurable
import org.jetbrains.amper.plugins.ExecutionAvoidance
import org.jetbrains.amper.plugins.Input
import org.jetbrains.amper.plugins.ModuleSources
import org.jetbrains.amper.plugins.Output
import org.jetbrains.amper.plugins.TaskAction
import java.nio.file.Path

/** Artifacts and module defaults supplied by the Toolchain. */
@Configurable
interface JvmApp {
    val runtimeClasspath: Classpath
    val jar: CompilationArtifact
    val classes: CompilationArtifact
    val resources: ModuleSources
    val name: String
    val version: String?
    val jdkVersion: Int
    val javaRelease: Int?
}

// The Toolchain must track custom output paths separately from the settings used as inputs.
@TaskAction(executionAvoidance = ExecutionAvoidance.Disabled)
fun buildImage(
    @Input app: JvmApp,
    @Input settings: JibSettings,
    @Output outputPaths: OutputPathsSettings,
    @Output outputDir: Path,
) {
    val tar = outputPaths.tar ?: outputDir.resolve("jib-image.tar")
    JibBuild(app, settings, outputDir).containerize(JibTarget.Tar(tar, outputPaths))
}

@TaskAction(executionAvoidance = ExecutionAvoidance.Disabled)
fun loadImage(@Input app: JvmApp, @Input settings: JibSettings, @Output outputDir: Path) {
    JibBuild(app, settings, outputDir).containerize(JibTarget.DockerDaemon)
}

@TaskAction(executionAvoidance = ExecutionAvoidance.Disabled)
fun publishImage(@Input app: JvmApp, @Input settings: JibSettings, @Output outputDir: Path) {
    requirePushTarget(settings.to.image, app.name, "to.image")
    JibBuild(app, settings, outputDir).containerize(JibTarget.Registry)
}
