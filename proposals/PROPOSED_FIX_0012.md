# PROPOSED_FIX_0012: Jib's defaults for image name, tag and push target

**Priority:** P2
**Touches:** `plugins/jib-plugin/src/Jib.kt`, new `plugins/jib-plugin/src/Defaults.kt`, `plugins/jib-plugin/src/settings.kt`, both `plugin.yaml`s, `plugins/ktor-plugin/src/Docker.kt`, `plugins/README.md`
**Depends on:** 0011 (ktor-plugin gets the same `to` block as jib-plugin)
**Unblocks:** 0013 (reports the resolved values)

## Principle

Both plugins follow the Jib Gradle plugin's defaults. After 0011 they have the same `from`/`to` settings, so one set of rules covers both.

Each plugin applies the rules in its own `toBuild`. The shared helper functions live in jib-plugin's `Defaults.kt`, which ktor-plugin already depends on. A default applies only when the user set nothing.

Upstream behaviour was checked in the sources of Jib Gradle plugin 3.5.2 (`ConfigurationPropertyValidator.getGeneratedTargetDockerTag`, `BuildImageTask`) and Ktor Gradle plugin 3.5.2 (`io/ktor/plugin/features/Docker.kt`).

| | Jib Gradle | Ktor Gradle | Today | After 0011 + 0012 (both plugins) |
|---|---|---|---|---|
| Image name | project name | `ktor-docker-image` | jib: module name · ktor: `ktor-docker-image` | module name |
| Tag, `to.image` unset | project version, `latest` if `unspecified` | `latest` + `imageTag` | jib: `latest` · ktor: `latest` + `imageTag` | module version, `latest` without one |
| Tag, `to.image` without tag | `latest` | — | `latest` | `latest` |
| Extra tags | `to.tags` | `latest` always | jib: `to.tags` · ktor: `latest` always | `to.tags`, nothing implicit |
| Push without a target | fails: "Missing target image parameter" | requires `externalRegistry` | jib: pushes to `docker.io/library/<module>` | fails like Jib |
| Exposed ports | none | none | none | unchanged |

## 1. Image name: the module name

ktor-plugin today defaults to `ktor-docker-image` (`ktor-plugin/src/settings.kt:29-30`), so two Ktor apps on one machine overwrite each other's image. After 0011 the Ktor tasks use `to.image` and get the same default as jib-plugin.

Unlike Jib, which fails on a project name that isn't a valid repository name, convert the module name to one:

```kotlin
// jib-plugin Defaults.kt
/** Docker repository names: lowercase `[a-z0-9]` separated by `.`, `_`, `__` or `-`. */
fun repositoryNameOf(moduleName: String): String {
    val name = moduleName.lowercase().replace(Regex("[^a-z0-9._-]+"), "-").trim('-', '.', '_')
    require(name.isNotEmpty()) { "Cannot derive an image name from module '$moduleName'; set 'to.image'" }
    return name
}
```

## 2. Tags: as Jib

The module version is `${module.settings.publishing.version}`. It is `null` by default; when set, it reaches the task even without `publishing.enabled` (verified 2026-10-04). Both `plugin.yaml`s pass it as `moduleVersion`.

- **`to.image` set:** used as is. A reference without a tag means `latest`. The module version is **not** applied.
- **`to.image` unset:** `<module name>:<version>`, or `<module name>:latest` without a version. Like Jib, log that the reference was generated and how to set one.
- **`to.tags`:** extra tags, none by default. `latest` is only added when listed.

```kotlin
// jib-plugin Defaults.kt
/** Jib's generated target reference: `<name>:<version>`, or `<name>:latest` without a version. */
fun generatedReference(moduleName: String, moduleVersion: String?): String {
    val tag = moduleVersion?.takeUnless { it.isBlank() || it == "unspecified" } ?: "latest"
    return "${repositoryNameOf(moduleName)}:$tag"
        .also { println("Tagging image with generated image reference $it. Set 'to.image' to use a different one.") }
}
```

Validate every tag (from `to.image`, `to.tags` or generated):

```kotlin
private val TAG = Regex("""[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}""")
fun requireValidTag(tag: String) = require(TAG.matches(tag)) {
    "Invalid image tag '$tag': use [A-Za-z0-9_.-], at most 128 characters, not starting with '.' or '-'"
}
```

The resolved reference is used everywhere: build target, `runDocker`, and reporting (0013).

**Behaviour change for Ktor users:** `latest` no longer moves implicitly. auth-demo pins `to.image: …/avans-college-auth:1.0.1`, and `render.yaml` pins `1.0.1`, so nothing breaks. Add to the README:

> Unlike the Ktor Gradle plugin, `publishImage` does not update `latest` unless you list it in `to.tags`.

## 3. Pushing needs an explicit target

**Today:** `jib` falls back to `to.image = <module name>`, which on Docker Hub means `docker.io/library/<module>`. That push can never succeed, and the error is a confusing 401 or 403.

**Proposal:** like Jib, the push tasks (`jib`, and ktor's `publishImage`) **require** `to.image`. The local tasks (`jibDockerBuild`, `jibBuildTar`, `buildImage`, `publishImageToLocalRegistry`, `runDocker`) keep the generated reference.

```kotlin
// jib-plugin Defaults.kt
fun requirePushTarget(image: String?, moduleName: String, setting: String): String = requireNotNull(image) {
    "Pushing to a registry needs '$setting', e.g. 'docker.io/<user>/$moduleName' or 'ghcr.io/<org>/$moduleName'. " +
        "To build locally, use the tarball or Docker daemon task."
}
```

ktor-plugin passes `setting = "docker.to.image"`, jib-plugin `"to.image"`.

## 4. Unset versus empty lists

**Today:** `extraDirectories.paths: []` re-enables the default `jib/` folder (`Jib.kt:148-149`), so users can't say "none".

**Proposal:** make it nullable in both plugins. `null` means use the default; an empty list means none. `List<T>?` arrives as `null` when unset (verified).

```kotlin
/** Unset: the module's `jib` folder, if it exists. `[]`: no extra directories. */
val paths: List<ExtraDirectorySettings>?
```

`run.ports` in ktor-plugin follows the same rule (0011).

## 5. Platform: `native` as an extra value (optional)

The default stays `linux/amd64`, as in Jib. Accept `os: native` in `from.platforms` for fast local builds on Apple Silicon. It resolves to `linux` and the host architecture. This adds a value; it doesn't change a default.

```kotlin
fun hostArchitecture(): String = when (val arch = System.getProperty("os.arch")) {
    "aarch64", "arm64" -> "arm64"
    "x86_64", "amd64" -> "amd64"
    else -> error("Unsupported host architecture '$arch' for platform 'native'")
}
```

## Not doing (deviates from upstream defaults)

- **Exposing a default port in the image.** Neither Jib nor Ktor sets `EXPOSE`. Users set `container.ports` (`docker.container.ports` in ktor-plugin).
- **Default OCI labels.** Both upstreams inherit the base image's labels; today the image describes itself as `ubuntu 26.04`. Users set `container.labels`. Revisit as an opt-in if it matters.
- **A Java runtime check in jib-plugin.** Ktor checks `jreVersion`; Jib doesn't. jib-plugin's default base uses the module JDK version, which is never below the release.
- **Applying the module version to a tagless `to.image`.** Considered and rejected on 2026-10-04: follow Jib.

## Verification

- Unit tests (0015) for `repositoryNameOf`, `generatedReference` (with version, `unspecified`, none), `requireValidTag`, `requirePushTarget`.
- `jibBuildTar` and `buildImage` without `to.image`: the tar's `manifest.json` `RepoTags` is `["auth-demo:<version>"]`, with no `latest`.
- `to.image: foo/bar` without a tag gives `foo/bar:latest`, even when the module has a version.
- `jib` and `publishImage` without `to.image` fail with the message above, before any network access.
- `extraDirectories.paths: []` with an existing `auth-demo/jib/` folder adds no extra layer.
