package io.ktor.toolchain.jib

/*
 * Image naming rules shared by the `jib-plugin` and `ktor-plugin` task actions, following the Jib Gradle plugin.
 */

/** A Docker repository name from a module name: lowercase `[a-z0-9]` separated by `.`, `_`, `__` or `-`s. */
fun repositoryNameOf(moduleName: String): String {
    val name = moduleName.lowercase()
        .replace(Regex("[^a-z0-9]+")) { separator ->
            separator.value.takeIf { it == "." || it == "_" || it == "__" || it.all { char -> char == '-' } } ?: "-"
        }
        .trim('-', '.', '_')
    require(name.isNotEmpty()) { "Cannot derive an image name from module '$moduleName'; set 'to.image'" }
    return name
}

/**
 * The target image reference. A reference with a tag is used as is; a digest is rejected. Otherwise the tag is the module version
 * (`settings.publishing.version`), or `latest` without one; an unset [image] is the module name.
 *
 * Jib tags an untagged `to.image` `latest`, but a Gradle build script can interpolate `project.version` into it.
 * `module.yaml` can't, so the version is applied here instead.
 */
fun targetReference(image: String?, moduleName: String, moduleVersion: String?): String {
    val repository = image ?: repositoryNameOf(moduleName)
    require('@' !in repository) {
        "'$repository' has a digest, but a target's digest is only known after the build. Use a tag, e.g. '${repository.substringBefore('@')}:1.0.0'."
    }
    if (hasTag(repository)) return repository
    val tag = moduleVersion?.takeUnless { it.isBlank() } ?: return "$repository:latest"
    require(TAG.matches(tag)) {
        "The module version '$tag' (settings.publishing.version) is not a valid image tag: use [A-Za-z0-9_.-], at most 128 " +
            "characters, not starting with '.' or '-'. Or put a tag in the image reference, e.g. '$repository:1.0.0'."
    }
    return "$repository:$tag"
}

/** Where [targetReference] took the name and tag from, for the build summary; `null` when the reference is fully explicit. */
fun targetOrigin(image: String?, moduleVersion: String?): String? {
    if (image != null && hasTag(image)) return null
    val tag = if (moduleVersion.isNullOrBlank()) "latest: no settings.publishing.version" else "tag from settings.publishing.version"
    return if (image == null) "name from the module, $tag" else tag
}

/** Like Jib: a push needs an explicit target, because a default such as `docker.io/library/<module>` can never succeed. */
fun requirePushTarget(image: String?, moduleName: String, setting: String): String = requireNotNull(image) {
    "Pushing to a registry needs '$setting', e.g. 'docker.io/<user>/${repositoryNameOf(moduleName)}' or " +
        "'ghcr.io/<owner>/${repositoryNameOf(moduleName)}'. To build locally, use the tarball or Docker daemon task."
}

/**
 * One Jib application layer cache per module, next to the task output directories (`build/tasks/_<module>_jib-cache`),
 * so `buildImage`, `loadImage`, `publishImage` and the jib tasks reuse each other's layers. Jib's cache is safe for concurrent builds.
 */
fun moduleCacheDir(taskOutputDir: java.nio.file.Path, moduleName: String): java.nio.file.Path =
    taskOutputDir.parent.resolve("_${moduleName}_jib-cache")

/** Unset: the module's `jib` folder, if it exists. `[]`: no extra directories. */
fun extraDirectoriesOrDefault(paths: List<ExtraDirectory>?, defaultDirectory: java.nio.file.Path): List<ExtraDirectory> =
    paths ?: listOfNotNull(defaultDirectory.takeIf { java.nio.file.Files.isDirectory(it) }?.let(::ExtraDirectory))

/** The tag sits in the last path segment; a `:` before it is a registry port (`localhost:5000/app`). */
internal fun hasTag(reference: String): Boolean = ':' in reference.substringAfterLast('/')

private val TAG = Regex("""[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}""")
