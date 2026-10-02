# PROPOSED_FIX_0012: Sensible defaults from module metadata

**Priority:** P2
**Touches:** `plugins/jib-plugin/src/ImageSpec.kt` (the resolver from 0011), both `settings.kt`s, both `plugin.yaml`s, `plugins/ktor-plugin/src/Docker.kt`, `auth-demo/module.yaml`, `auth-demo/render.yaml`
**Depends on:** 0011 (all defaults live in `resolve`), 0004 (`dockerRunCommand` takes the resolved reference)
**Unblocks:** 0013 (reports the resolved values)

Every default below is applied **only when the user set nothing**. Explicit settings always win (that's the precedence from 0011).

## 1. Image name: the module name, validated

**Today:** Jib uses `${module.name}`; Ktor uses `"ktor-docker-image"` (`settings.kt:30`). Two Ktor apps on one machine overwrite each other's image, and the jib and Ktor tasks of the same module produce differently named images.

**Proposal:** both plugins default to a Docker-safe form of the module name.

```kotlin
/** Docker repository names: lowercase `[a-z0-9]` separated by `.`, `_`, `__` or `-`. */
internal fun repositoryNameOf(moduleName: String): String {
    val name = moduleName.lowercase().replace(Regex("[^a-z0-9._-]+"), "-").trim('-', '.', '_')
    require(name.isNotEmpty()) { "Cannot derive an image name from module '$moduleName'; set 'docker.localImageName'" }
    return name
}
```

```kotlin
// settings.kt (ktor)
/** The local image name. Defaults to the module name (e.g. `auth-demo`). The Ktor Gradle plugin's default was `ktor-docker-image`. */
val localImageName: String?
```

auth-demo keeps its deliberate repository name: `externalRegistry.project: avans-college-auth` stays explicit (see section 3). The local name changes from `ktor-docker-image` to `auth-demo`, which only affects `runDocker` and `docker images`.

## 2. Tag: the version is the primary tag; `latest` is opt-in

**Today:** the target is untagged, which means `:latest`, and `imageTag` is added as an extra tag (`Docker.kt:117-118`). Every publish of a feature build or release candidate also moves `latest`. That copies the Ktor Gradle plugin, but it's a surprising deployment policy.

**Proposal:**

```yaml
docker:
  imageTag: 1.0.1           # optional; primary tag
  additionalTags: [latest]  # optional; explicit
```

Resolution order for the primary tag:

1. `docker.imageTag` (ktor) / the tag in `to.image` (jib)
2. `${module.settings.publishing.version}`, when the module declares one
3. `latest`, as a documented fallback for local development

```kotlin
internal fun resolveTag(explicit: String?, moduleVersion: String?): String =
    (explicit ?: moduleVersion?.takeUnless { it.isBlank() || it == "unspecified" } ?: "latest")
        .also { require(TAG.matches(it)) { "Invalid image tag '$it': use [A-Za-z0-9_.-], at most 128 characters, not starting with '.' or '-'" } }

private val TAG = Regex("""[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}""")
```

`plugin.yaml` (both plugins):

```yaml
      moduleVersion: ${module.settings.publishing.version}
```

`PublishingSettings.version` is exposed in the 0.12.2 schema. Before relying on it, check what it resolves to when `publishing` isn't configured (null, empty, or a placeholder); `resolveTag` already ignores blank and `unspecified`. Never derive the tag from the Kotlin or Ktor version: those describe the toolchain, not the application.

The resolved reference becomes `<image>:<tag>`, and the same value is used everywhere: build target, `runDocker`, and reporting (0013). This removes the separate string assembly in `Docker.kt:95`.

**Behaviour change for Ktor users:** `latest` no longer moves implicitly. auth-demo pins `1.0.1` in `render.yaml` (0001), so nothing breaks. Document it in the README:

> Unlike the Ktor Gradle plugin, `publishImage` does not update `latest` unless you list it in `additionalTags`.

## 3. Publishing destination: explicit registry, inferred repository name

**Today:**

- Ktor requires `externalRegistry.project`.
- `jib` (the registry push task) silently falls back to `to.image = <module name>`, which on Docker Hub means `docker.io/library/<module>`. That push can never succeed, and the error is a confusing 401 or 403.

**Proposal:**

- ktor: `externalRegistry.project` defaults to the resolved image name, so Docker Hub needs only `namespace`. `hostname` stays optional, and Docker Hub is the default registry.
- jib: the `jib` task **requires** an explicit `to.image`. The local tasks (`jibDockerBuild`, `jibBuildTar`) keep defaulting to the module name.

```kotlin
// jib task
val image = requireNotNull(to.image) {
    "'jib' pushes to a registry and needs 'to.image', e.g. 'docker.io/<user>/$moduleName' or 'ghcr.io/<org>/$moduleName'. " +
        "To build locally, use 'jibDockerBuild' or 'jibBuildTar'."
}
```

```kotlin
// ktor ExternalRegistrySettings
/** Repository name. Defaults to the local image name (module name). */
val project: String?
```

## 4. Unset versus empty lists

**Today:** `portMappings: []` falls back to `8080:8080` (`Docker.kt:89`), and `extraDirectories.paths: []` re-enables the default `jib/` folder (`Jib.kt:144`). Users can't say "none".

**Proposal:** make these settings nullable. `null` means use the default; an empty list means none.

```kotlin
/** Port mappings for `runDocker`. Unset: publish the application port (see [port]). `[]`: publish nothing. */
val portMappings: List<PortMappingSettings>?

/** Unset: the module's `jib` folder, if it exists. `[]`: no extra directories. */
val paths: List<ExtraDirectorySettings>?
```

`List<T>?` is already supported by `@Configurable` (`container.args`, `container.entrypoint`).

## 5. Ports: application port, image metadata and host binding are separate

**Today:** the image exposes nothing (`ExposedPorts: {}`, verified in the scratch build), and `runDocker` hard-codes `8080`.

**Proposal:**

```kotlin
/** The port the application listens on inside the container. Exposed in the image and used for `runDocker`'s default mapping. */
val port: Int
    get() = 8080
```

- Image: `EXPOSE <port>/tcp` unless `jib.container.ports` is set explicitly.
- `runDocker`: `portMappings ?: listOf("$port:$port/tcp")`.
- KDoc: "The application must actually listen on this port. In auth-demo, `PORT` in `application.yaml` defaults to 8080." Render sets `PORT=10000` and ignores `EXPOSE`, so that's unaffected.

## 6. OCI labels that describe the application

**Today:** the image inherits the base image's labels: `org.opencontainers.image.title: ubuntu`, `org.opencontainers.image.version: 26.04` (verified). Registries and `docker inspect` therefore describe the app as Ubuntu.

**Proposal:** set defaults that user labels can override.

```kotlin
val defaultLabels = mapOf(
    "org.opencontainers.image.title" to imageName,
    "org.opencontainers.image.version" to tag,
    "org.opencontainers.image.base.name" to baseImage,
)
container.labels = defaultLabels + (spec.container.labels ?: emptyMap())
```

Optionally add `org.opencontainers.image.description` and `org.opencontainers.image.url` from `publishing.pom.description` / `publishing.pom.url` when present (both are in the 0.12.2 schema).

Deliberately left out: `org.opencontainers.image.created`. It would break the reproducible `EPOCH` creation time.

## 7. One runtime check for both plugins

Move the Java check from `Docker.kt:108-113` into `resolveRuntime` (0011) so jib-plugin gets it too:

```kotlin
internal fun resolveRuntime(spec: ImageSpec, facts: ModuleFacts): Int {
    val runtime = spec.javaVersion ?: facts.jdkVersion
    val target = facts.javaRelease ?: facts.jdkVersion
    require(runtime >= target) {
        "The image runs Java $runtime but the module targets Java $target. Set the Java version (ktor: 'docker.jreVersion') to at least $target, or lower 'settings.jvm.release'."
    }
    if (spec.baseImage != null && spec.javaVersion == null) {
        log.warn("Custom base image '${spec.baseImage}': its Java version can't be checked. Set the Java version to the version it provides.")
    }
    return runtime
}
```

As your teammate noted, a custom base image doesn't reveal its Java version, so the check can only validate what the user declares. The warning makes that limitation visible instead of implying safety.

The default runtime stays the **JDK version**, not `release`. Compiling with JDK 25 and `release: 21` could run on a 21 JRE, but dependencies compiled for 25 would break. The conservative default avoids that, and users can opt down with `jreVersion`.

## 8. Platform: visible, with a native option

The default stays `linux/amd64` (what most hosts, Render included, run). Two additions:

- Print the resolved platform on every build (0013).
- Accept `native` as a platform value for fast local iteration on Apple Silicon:

```kotlin
private fun parsePlatform(value: String): Pair<String, String> = when (value) {
    "native" -> "linux" to when (val arch = System.getProperty("os.arch")) {
        "aarch64", "arm64" -> "arm64"
        "x86_64", "amd64" -> "amd64"
        else -> error("Unsupported host architecture '$arch' for platform 'native'")
    }
    else -> value.split("/", limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] }
        ?: error("Invalid platform '$value', expected '<os>/<architecture>' (e.g. 'linux/arm64') or 'native'")
}
```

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

Gone: `jreVersion: 25` (it's the JDK default), `platforms: [linux/amd64]` (the default), and `credHelper: desktop` (removed in 0005). Once auth-demo declares `settings.publishing.version`, `imageTag` can go too, and the version then lives in one place. `render.yaml`'s `image.url` is the only other place to bump.

## Verification

- Unit tests (0015) for `repositoryNameOf`, `resolveTag` (explicit, from module version, fallback, invalid), `parsePlatform` (`native`, valid, invalid), and `resolveRuntime` (fails below release; warns for a custom base image).
- The auth-demo tar's `manifest.json` `RepoTags` is `["auth-demo:1.0.1"]`, with no `latest`. `config.json` has `ExposedPorts: {"8080/tcp": {}}` and `org.opencontainers.image.title: auth-demo`.
- `jib` without `to.image` fails with the message above, before any network access.
