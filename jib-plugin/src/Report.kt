package io.ktor.toolchain.jib

import com.google.cloud.tools.jib.api.JibContainer
import java.nio.file.Path

/*
 * What a build produces, printed before and after every build and by the `imageConfig`/`jibConfig` commands.
 * Environment variables and credentials appear by name only, never by value (0004).
 */

/** The plan: image, base, platform, entrypoint. [target] `null` describes the configuration without a destination. */
fun JibBuild.describe(entrypoint: List<String>?, target: JibTarget?): String = buildString {
    row("Image", (listOf(to.reference) + tags.map { "+$it" }).joinToString(" ") + toOrigin?.let { "  ($it)" }.orEmpty())
    row("Base", from.reference + fromOrigin?.let { "  ($it)" }.orEmpty())
    row("Java", "$targetJavaVersion (module target)")
    if (platforms.size > 1) {
        row("Platforms", platforms.joinToString { "$it" } + " (multi-platform registry output)" + platformsOrigin?.let { "  ($it)" }.orEmpty())
    } else {
        row("Platform", (platforms.singleOrNull()?.toString() ?: "linux/amd64") + platformsOrigin?.let { "  ($it)" }.orEmpty())
    }
    row("Entrypoint", entrypoint?.joinToString(" ") ?: "none")
    container.args?.let { row("Args", it.joinToString(" ")) }
    files.rules.forEachIndexed { index, rule ->
        val owner = rule.ownership ?: return@forEachIndexed
        // Jib parses each component independently and leaves the ID at zero for a name.
        val uid = owner.substringBefore(':').toLongOrNull()
        val gid = owner.substringAfter(':', "0").toLongOrNull()
        if (uid == null || gid == null) {
            row("Warning", "files.rules[$index].ownership '$owner' writes numeric IDs ${uid ?: 0}:${gid ?: 0} " +
                "in the tar header. Jib does not look up names in the base image. Use numeric UID:GID to set both IDs.")
        }
    }
    if (target == null || target == JibTarget.Registry) row("Push auth", to.credentials.describe())
    if (target == null) {
        if (from.credentials != RegistryCredentials()) row("Pull auth", from.credentials.describe())
        row("Env", container.environment.keys.joinToString().ifEmpty { "none" } + "  (names only)")
        row("Ports", container.ports.joinToString().ifEmpty { "none" })
        row("Labels", container.labels.keys.joinToString().ifEmpty { "none" })
        row("Extra dirs", extraDirectories.joinToString { "${it.from} -> ${it.into}" }.ifEmpty { "none" })
        row("User", container.user ?: "base image default")
        row("Mode", if (application.mode == ApplicationModeSetting.Packaged) "packaged (JAR)" else "exploded (classes and resources)")
        if (application.jvmFlags.isNotEmpty()) {
            row("JVM flags", "configured in ${jvmFlagsOrigin ?: "module.yaml"}")
        }
    }
}.trimEnd()

/** The result: digest, where the image went, and what to do next. Paths are relative to the working directory when below it. */
fun JibBuild.describeResult(container: JibContainer, target: JibTarget, nextStep: String? = null, workingDir: Path = Path.of("").toAbsolutePath()): String =
    buildString {
        row("Digest", container.digest.toString())
        when (target) {
            is JibTarget.Tar -> {
                val path = target.path.toAbsolutePath().let { if (it.startsWith(workingDir)) workingDir.relativize(it) else it }
                row("Tarball", path.toString())
                row("Next", nextStep ?: "docker load -i '$path'")
            }
            is JibTarget.DockerDaemon -> {
                row("Loaded", to.reference)
                row("Next", nextStep ?: "${target.executable ?: "docker"} run --rm ${to.reference}")
            }
            JibTarget.Registry -> row("Pushed", "${container.targetImage}@${container.digest}")
        }
    }.trimEnd()

/** Which credentials Jib uses, by name: never a password or a helper's environment values. */
internal fun RegistryCredentials.describe(): String = when {
    username != null -> "username '$username', token from host variable \$$passwordFromHost"
    credHelper != null -> "credential helper '$credHelper'"
    else -> "Docker config (docker login), then built-in helpers"
}

private fun StringBuilder.row(label: String, value: String) {
    append(label.padEnd(11)).append(value).append('\n')
}

/**
 * The configuration as `imageConfig`/`jibConfig` print it, including the entrypoint Jib will write.
 * Needs neither Docker nor network access; base image credentials aren't resolved.
 */
fun JibBuild.describeConfig(): String {
    validateImages()
    val preview = copy(from = from.copy(credentials = RegistryCredentials()))
    return describe(preview.containerBuilder().toContainerBuildPlan().entrypoint, target = null)
}
