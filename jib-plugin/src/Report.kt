package io.ktor.toolchain.jib

import com.google.cloud.tools.jib.api.JibContainer
import java.nio.file.Path

internal fun JibFilesConfig.ownershipWarnings(): List<String> = buildList {
    rules.forEachIndexed { index, rule ->
        val owner = rule.ownership ?: return@forEachIndexed
        // Jib parses each component independently and leaves the ID at zero for a name.
        val uid = owner.substringBefore(':').toLongOrNull()
        val gid = owner.substringAfter(':', "0").toLongOrNull()
        if (uid == null || gid == null) {
            add("files.rules[$index].ownership '$owner' writes numeric IDs ${uid ?: 0}:${gid ?: 0} " +
                "in the tar header. Jib does not look up names in the base image. Use numeric UID:GID to set both IDs.")
        }
    }
}

/** The result: digest, where the image went, and what to do next. Paths are relative to the working directory when below it. */
fun JibBuild.describeResult(container: JibContainer, target: JibTarget, workingDir: Path = Path.of("").toAbsolutePath()): String =
    buildString {
        row("Digest", container.digest.toString())
        when (target) {
            is JibTarget.Tar -> {
                val path = target.path.toAbsolutePath().let { if (it.startsWith(workingDir)) workingDir.relativize(it) else it }
                row("Tarball", path.toString())
                row("Next", "docker load -i '$path'")
            }
            is JibTarget.DockerDaemon -> {
                row("Loaded", to.reference)
                row("Next", "${target.executable ?: "docker"} run --rm ${to.reference}")
            }
            JibTarget.Registry -> row("Pushed", "${container.targetImage}@${container.digest}")
        }
    }.trimEnd()

private fun StringBuilder.row(label: String, value: String) {
    append(label.padEnd(11)).append(value).append('\n')
}
