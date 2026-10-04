# PROPOSED_FIX_0012: Defaults that follow the upstream Gradle plugins

**Priority:** P2
**Touches:** `plugins/jib-plugin/src/Jib.kt`, new `plugins/jib-plugin/src/Defaults.kt`, both `settings.kt`s, both `plugin.yaml`s, `plugins/ktor-plugin/src/Docker.kt`, `plugins/README.md`
**Depends on:** 0004 (`dockerRunCommand` takes the resolved reference)
**Unblocks:** 0013 (reports the resolved values)

## Principle

Each plugin follows the defaults of the Gradle plugin it mirrors:

- **jib-plugin** follows the Jib Gradle plugin.
- **ktor-plugin** follows the Ktor Gradle plugin. Its one deviation: the image tag defaults to the module version instead of `latest`.

A default applies only when the user set nothing.

0011 (one shared resolver) is postponed, so each plugin applies its defaults in its own `toBuild`. The plugins share small helper functions from jib-plugin (`Defaults.kt`), not a common settings model.

Upstream behaviour below was checked in the sources of Jib Gradle plugin 3.5.2 (`ConfigurationPropertyValidator.getGeneratedTargetDockerTag`, `BuildImageTask`) and Ktor Gradle plugin 3.5.2 (`io/ktor/plugin/features/Docker.kt`).

| | Jib Gradle | Ktor Gradle | Today | After 0012 |
|---|---|---|---|---|
| Image name | project name | `ktor-docker-image` | jib: module name · ktor: `ktor-docker-image` | module name, both plugins |
| Tags | `<name>:<version>`, or `:latest` if the version is `unspecified` | `latest` + `imageTag` (default `latest`) | jib: `latest` · ktor: `latest` + `imageTag` | jib: as Jib · ktor: `<version>` + `latest` |
| Push without a target | fails: "Missing target image parameter" | requires `externalRegistry` | jib: pushes to `docker.io/library/<module>` | jib: fails like Jib |
| Exposed ports | none | none | none | unchanged |
| `runDocker` ports | — | `8080:8080/tcp` | `8080:8080/tcp` (also when `[]`) | unset: `8080:8080/tcp` · `[]`: none |

## 1. Image name: the module name

**Today:** ktor-plugin defaults to `"ktor-docker-image"` (`ktor-plugin/src/settings.kt:29-30`). Two Ktor apps on one machine overwrite each other's image, and the jib and Ktor tasks of the same module produce differently named images.

**Proposal:** both plugins default to the module name, as Jib does with the Gradle project name.

```kotlin
// ktor settings.kt
/** The local image name. Defaults to the module name (e.g. `auth-demo`). The Ktor Gradle plugin's default was `ktor-docker-image`. */
val localImageName: String?
```

Unlike Jib, which fails on a project name that isn't a valid repository name, convert it to one:

```kotlin
// jib-plugin Defaults.kt
/** Docker repository names: lowercase `[a-z0-9]` separated by `.`, `_`, `__` or `-`. */
fun repositoryNameOf(moduleName: String): String {
    val name = moduleName.lowercase().replace(Regex("[^a-z0-9._-]+"), "-").trim('-', '.', '_')
    require(name.isNotEmpty()) { "Cannot derive an image name from module '$moduleName'; set the image name explicitly" }
    return name
}
```

ktor-plugin's `plugin.yaml` gets `moduleName: ${module.name}` on every task.

## 2. Tags

The module version is `${module.settings.publishing.version}`. Both `plugin.yaml`s pass it as `moduleVersion` on every task.

### jib-plugin: as Jib

- **`to.image` set:** use it as is. A reference without a tag means `latest` (Jib's rule); the module version is **not** applied.
- **`to.image` unset:** `<module name>:<version>`, or `<module name>:latest` when there is no version. Like Jib, log that the reference was generated and how to set one.
- **`to.tags`:** extra tags, default none. `latest` is only added when listed.

```kotlin
// jib-plugin Defaults.kt
/** Jib's generated target reference: `<name>:<version>`, or `<name>:latest` without a version. */
fun generatedReference(moduleName: String, moduleVersion: String?): String {
    val tag = moduleVersion?.takeUnless { it.isBlank() || it == "unspecified" } ?: "latest"
    return "${repositoryNameOf(moduleName)}:$tag"
        .also { println("Tagging image with generated image reference $it. Set 'to.image' to use a different one.") }
}
```

### ktor-plugin: as Ktor, with the version as primary tag

- **`imageTag`:** the primary tag. Defaults to the module version, or `latest` when there is none. Upstream's default is `latest`.
- **`tags` (new):** extra tags, named after Jib's `to.tags`. Defaults to `[latest]`, so `latest` moves on every build, as upstream. Set `tags: []` to stop that (see section 4).

```kotlin
/** The primary image tag. Defaults to the module version (`settings.publishing.version`), else `latest`. */
val imageTag: String?

/** Extra tags. Unset: `[latest]`, as the Ktor Gradle plugin always tags `latest`. `[]`: only [imageTag]. */
val tags: List<String>?
```

The target becomes `<image>:<imageTag>` with `tags` as additional tags, instead of today's untagged target plus `imageTag` as an extra tag (`Docker.kt:172-173`). The same `<image>:<imageTag>` is used for `runDocker` (`Docker.kt:95`) and for reporting (0013).

Validate tags in both plugins:

```kotlin
private val TAG = Regex("""[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}""")
fun requireValidTag(tag: String) = require(TAG.matches(tag)) {
    "Invalid image tag '$tag': use [A-Za-z0-9_.-], at most 128 characters, not starting with '.' or '-'"
}
```

**Before relying on the version:** check what `${module.settings.publishing.version}` resolves to when a module doesn't configure `publishing` (null, empty, or a placeholder). `generatedReference` already ignores blank and `unspecified`.

auth-demo pins `imageTag: 1.0.1`, so its tags stay `1.0.1` and `latest`.

## 3. Publishing destination

**Today:** `jib` (the registry push task) falls back to `to.image = <module name>`, which on Docker Hub means `docker.io/library/<module>`. That push can never succeed, and the error is a confusing 401 or 403.

**Proposal:**

- **jib-plugin:** like Jib, the `jib` task **requires** `to.image`. `jibDockerBuild` and `jibBuildTar` keep generating a reference (section 2).

  ```kotlin
  // jib task
  val image = requireNotNull(to.image) {
      "'jib' pushes to a registry and needs 'to.image', e.g. 'docker.io/<user>/$moduleName' or 'ghcr.io/<org>/$moduleName'. " +
          "To build locally, use 'jibDockerBuild' or 'jibBuildTar'."
  }
  ```

- **ktor-plugin:** `externalRegistry.project` becomes optional and defaults to the image name, so Docker Hub needs only `namespace`. `hostname` stays optional; Docker Hub is the default registry.

  ```kotlin
  /** Repository name. Defaults to the local image name (the module name). */
  val project: String?
  ```

## 4. Unset versus empty lists

**Today:** `portMappings: []` falls back to `8080:8080` (`Docker.kt:96-97`), and `extraDirectories.paths: []` re-enables the default `jib/` folder (`Jib.kt:148-149`). Users can't say "none".

**Proposal:** make these settings nullable. `null` means use the default; an empty list means none.

```kotlin
/** Port mappings for `runDocker`. Unset: `8080:8080/tcp`, as the Ktor Gradle plugin. `[]`: publish nothing. */
val portMappings: List<PortMappingSettings>?

/** Unset: the module's `jib` folder, if it exists. `[]`: no extra directories. */
val paths: List<ExtraDirectorySettings>?
```

The new ktor `tags` (section 2) follows the same rule. `List<T>?` is already supported by `@Configurable` (`container.args`, `container.entrypoint`).

## 5. Platform: `native` as an extra value (optional)

The default stays `linux/amd64`, as in Jib. Move the platform parser from `Docker.kt:174-178` into `Defaults.kt` and also accept `native`, for fast local builds on Apple Silicon. This adds a value; it doesn't change a default.

```kotlin
fun parsePlatform(value: String): Pair<String, String> = when (value) {
    "native" -> "linux" to when (val arch = System.getProperty("os.arch")) {
        "aarch64", "arm64" -> "arm64"
        "x86_64", "amd64" -> "amd64"
        else -> error("Unsupported host architecture '$arch' for platform 'native'")
    }
    else -> value.split("/", limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] }
        ?: error("Invalid platform '$value', expected '<os>/<architecture>' (e.g. 'linux/arm64') or 'native'")
}
```

## Not doing (deviates from upstream defaults)

- **Exposing a default port in the image.** Neither Jib nor Ktor sets `EXPOSE`. Users who want it set `container.ports` (jib-plugin) or, after 0011, `docker.jib.container.ports` (ktor-plugin).
- **Default OCI labels.** Both upstreams inherit the base image's labels; today the image describes itself as `ubuntu 26.04`. Users can set `container.labels` (jib-plugin). Revisit as an opt-in if it matters.
- **Moving the Java runtime check into jib-plugin.** Ktor checks `jreVersion` (`Docker.kt:164-167`); Jib doesn't. jib-plugin's default base image uses the module JDK version, which is never below the release, so the check could only fail for a custom base image whose Java version it can't know anyway.

## Resulting auth-demo config

```yaml
plugins:
  ktor-plugin:
    enabled: true
    docker:
      imageTag: 1.0.1
      environment:
        image: { HOST: 0.0.0.0 }
        host: { JWT_SECRET: JWT_SECRET }
      externalRegistry:
        namespace: vergauwensimon
        project: avans-college-auth     # deliberate name; would default to 'auth-demo'
```

Optional cleanup: `jreVersion: 25` and `platforms: [linux/amd64]` equal the defaults. Once auth-demo declares `settings.publishing.version`, `imageTag` can go too, and the version then lives in one place. `render.yaml`'s `image.url` is the only other place to bump.

The local image name changes from `ktor-docker-image` to `auth-demo`, which only affects `runDocker` and `docker images`. Call that out in the README.

## Verification

- Unit tests (0015) for `repositoryNameOf`, `generatedReference` (with version, `unspecified`, none), `requireValidTag`, `parsePlatform` (`native`, valid, invalid).
- jib-plugin: `jibBuildTar` without `to.image` writes a tar whose `manifest.json` `RepoTags` is `["auth-demo:<version>"]`, with no `latest`.
- jib-plugin: `jib` without `to.image` fails with the message above, before any network access.
- ktor-plugin: the auth-demo tar has `RepoTags` `["auth-demo:1.0.1", "auth-demo:latest"]`; with `tags: []`, only `auth-demo:1.0.1`.
- ktor-plugin: `portMappings: []` gives a `docker run` without `-p`.
