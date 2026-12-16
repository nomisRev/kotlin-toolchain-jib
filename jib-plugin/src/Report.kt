package io.ktor.toolchain.jib

import com.google.cloud.tools.jib.api.JibContainer
import java.nio.file.Path

/** The result: digest, where the image went, and what to do next. Paths are relative to the working directory when below it. */
internal fun JibBuild.describeResult(container: JibContainer, target: JibTarget, workingDir: Path = Path.of("").toAbsolutePath()): String =
    buildString {
        row("Digest", container.digest.toString())
        when (target) {
            is JibTarget.Tar -> {
                val path = target.path.toAbsolutePath().let { if (it.startsWith(workingDir)) workingDir.relativize(it) else it }
                row("Tarball", path.toString())
                row("Next", "docker load -i '$path'")
            }
            JibTarget.DockerDaemon -> {
                row("Loaded", targetImage)
                row("Next", "${settings.dockerClient.executable ?: "docker"} run --rm ${targetImage}")
            }
            JibTarget.Registry -> row("Pushed", "${container.targetImage}@${container.digest}")
        }
    }.trimEnd()

private fun StringBuilder.row(label: String, value: String) {
    append(label.padEnd(11)).append(value).append('\n')
}
