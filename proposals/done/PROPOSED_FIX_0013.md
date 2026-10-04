# PROPOSED_FIX_0013: Tell users what was built, where it went, and what to do next

**Priority:** P2 (UX)
**Touches:** `plugins/jib-plugin/src/JibBuild.kt`, new `plugins/jib-plugin/src/Report.kt`, both `plugin.yaml`s, `plugins/ktor-plugin/src/Docker.kt`, `plugins/README.md`
**Depends on:** 0011 and 0012 (done; the summary is built from `JibBuild`, which both plugins produce), 0004 (redaction rules)
**Unblocks:** 0014 (shares the cache-location change)

## Problems

1. **No result summary.** `./kotlin do buildImage` ends with `buildImage successful`. The tar is at `build/tasks/_auth-demo_buildImage@ktor-plugin/jib-image.tar`, a path users have to discover, and one with an `@` that needs quoting in some shells. `publishImage` doesn't print the pushed reference or digest, which is exactly what you paste into Render or a Kubernetes manifest.
2. **No way to check the configuration without Docker or a registry.** Every task pulls the base image first.
3. **`publishImageToLocalRegistry` sounds like a registry push.** It loads the image into the local Docker daemon.
4. **The layer cache isn't shared.** Each task caches in its own `<taskOutputDir>/cache` (`JibBuild.kt:145`), so `buildImage`, `publishImageToLocalRegistry` and `publishImage` each rebuild the application layers from scratch.
5. **Logging is plain `println`** (`JibBuild.kt:421`), so warnings and info look the same.

## Proposed solution

### 1. A summary block before and after every build (`Report.kt`)

```kotlin
internal data class BuildSummary(
    val image: String,                 // resolved <name>:<tag>
    val additionalTags: List<String>,
    val baseImage: String,
    val javaVersion: Int,
    val platforms: List<String>,
    val mainClass: String?,            // null for a custom entrypoint
    val target: JibTarget,
)

internal fun BuildSummary.printPlan() = println(
    """
    |Image      $image${additionalTags.joinToString("") { " +$it" }}
    |Base       $baseImage (Java $javaVersion)
    |Platform   ${platforms.ifEmpty { listOf("linux/amd64") }.joinToString()}
    |Entrypoint ${mainClass?.let { "java … $it" } ?: "custom"}
    """.trimMargin(),
)

internal fun BuildSummary.printResult(container: JibContainer, projectDir: Path) {
    println("Digest     ${container.digest}")
    when (val t = target) {
        is JibTarget.Tar -> {
            val relative = projectDir.relativize(t.path)
            println("Tarball    $relative")
            println("Next       docker load -i '$relative'")
        }
        is JibTarget.DockerDaemon -> println("Next       docker run --rm -p 8080:8080 $image   (or: ./kotlin do runDocker)")
        JibTarget.Registry -> println("Pushed     ${container.targetImage}@${container.digest}")
    }
}
```

Example output for `publishImage`:

```
Image      docker.io/vergauwensimon/avans-college-auth:1.0.1
Base       eclipse-temurin:25-jre (Java 25)
Platform   linux/amd64
Entrypoint java … college.ServerKt
…Jib progress…
Digest     sha256:0fe7a779…
Pushed     docker.io/vergauwensimon/avans-college-auth:1.0.1@sha256:0fe7a779…
```

Redaction (from 0004): the summary never prints environment values, credentials or helper environments. Environment variables appear as names only, if at all. `projectDir` is `${module.rootDir}/..` or a new `projectRoot` parameter; the goal is a path the user can paste.

### 2. A configuration-inspection command

A task that resolves everything and prints it, with no Docker, no registry and no base-image pull:

```yaml
# ktor-plugin/plugin.yaml (same shape in jib-plugin as `jibConfig`)
  imageConfig:
    action: !io.ktor.toolchain.imageConfig
      # …same inputs as buildImage…
commands:
  - name: imageConfig
    performedBy: imageConfig
```

```kotlin
/** `imageConfig`: prints the resolved image configuration. Needs neither Docker nor network access. */
@TaskAction(executionAvoidance = ExecutionAvoidance.Disabled)
fun imageConfig(/* same parameters as buildImage */) {
    val build = toBuild(/* same arguments as buildImage */)
    build.summary(JibTarget.Tar(outputPaths.tar ?: outputDir.resolve("jib-image.tar"))).printPlan()
    println("Tags       ${(listOf(build.to.reference) + build.tags).joinToString()}")
    println("Ports      ${build.container.ports.joinToString().ifEmpty { "none" }}")
    println("Env        ${build.container.environment.keys.joinToString().ifEmpty { "none" }}   (names only)")
    println("Extra dirs ${build.extraDirectories.joinToString { it.from.toString() }.ifEmpty { "none" }}")
    println("Labels     ${build.container.labels.entries.joinToString { "${it.key}=${it.value}" }}")
}
```

This is also the quickest way to see which defaults applied (image name, tag, base image). A good exercise for students, too.

### 3. A clearer alias, keeping the Gradle name

```yaml
commands:
  - name: publishImageToLocalRegistry   # Ktor Gradle name, kept for parity
    performedBy: publishImageToLocalRegistry
  - name: loadImage                     # what it actually does: load into the local Docker daemon
    performedBy: publishImageToLocalRegistry
```

Update the README to lead with `loadImage` and mention the Gradle name once.

### 4. One application-layer cache per module

```kotlin
// JibBuild.containerize
.setApplicationLayersCache(applicationCacheDir)
```

```kotlin
data class JibBuild(
    // …
    /** Shared by all image tasks of the module, so switching between buildImage/loadImage/publishImage reuses layers. */
    val applicationCacheDir: Path = workDir.resolve("cache"),
)
// in both plugins' toBuild: applicationCacheDir = outputDir.parent.resolve("_${moduleName}_jib-cache")
```

`workDir.parent` is `build/tasks/` under the current layout (0010 explains the assumption). The cache sits outside any single task's `@Output` directory, so it doesn't count toward a task's outputs. That may also matter for 0014. Jib's cache is designed for repeated and concurrent builds: it writes entries to temporary files and moves them into place. Two image tasks of the same module running in parallel are still worth a quick test.

### 5. A minimal logger

```kotlin
internal object log {
    fun info(message: String) = println(message)
    fun warn(message: String) = println("Warning: $message")
}

private fun log(event: LogEvent) = when (event.level) {
    LogEvent.Level.ERROR -> System.err.println(event.message)
    LogEvent.Level.WARN -> log.warn(event.message)
    LogEvent.Level.LIFECYCLE -> log.info(event.message)
    else -> Unit
}
```

The earlier proposals already call `log.warn`. This gives that call a single implementation that can later move to the Toolchain's logging API, if the plugin API exposes one.

### 6. `runDocker` niceties

- `--name <image-name>`: `docker ps` shows `auth-demo` instead of a random name. Remove the old container first with `docker rm -f` if one exists (or let the `--name` conflict error explain it).
- Optional heuristic from 0002: after start, if the mapped port refuses connections while the container runs, print the "listen on 0.0.0.0" hint.

## Verification

- `./kotlin do imageConfig` works with Docker stopped and the network off.
- `./kotlin do buildImage`: the last lines print the relative tar path and a `docker load` command that works when pasted.
- `./kotlin do buildImage && ./kotlin do loadImage`: the second build logs reused application layers (Jib reports cached layers). Compare its time with today's.
- `./kotlin do loadImage` and `./kotlin do publishImageToLocalRegistry` behave identically.

## What 0011 and 0012 change here (2026-10-04)

- **The reference to report is `build.to.reference`.** It's already the resolved `<image>:<tag>`. Unlike Jib, the plugins don't log "Tagging image with generated image reference …", so the summary's `Image` line is where users see a generated name or a version tag. Mark it, e.g. `Image auth-demo:1.0.1 (module name, settings.publishing.version)`.
- **The tarball path** is `outputPaths.tar` when set (ktor-plugin's `buildImage` now honours it too).
- **The "Next" hint for the Docker daemon** differs per plugin:
  - ktor-plugin knows `run.ports`, so print the real mapping, or point to `./kotlin do runDocker`.
  - jib-plugin has no `run` block, so print `docker run --rm <reference>`.
- **`runDocker --name`:** the image is now a full reference (`docker.io/vergauwensimon/avans-college-auth:1.0.1`), which isn't a valid container name. Use `repositoryNameOf(moduleName)`, i.e. `auth-demo`.
- **`imageConfig` / `jibConfig`** take the same parameters as `buildImage` / `jibBuildTar`: 19 lines per task in `plugin.yaml` since 0011. They need no network, so they can skip `extraDirectories`' `@Input` only if the Toolchain allows an un-annotated `Path`-holding parameter, which it doesn't (verified for 0011). Copy the block as is.
- **Redaction:** also never print `run.environment` or `run.environmentFromHost` values. Names only, as `runDocker` already does.
- **The cache:** set `applicationCacheDir` in both `toBuild`s. `buildImage` is now skipped when nothing changed (see 0014), so a cache outside the task's `@Output` directory doesn't affect avoidance either way.

## Implementation (2026-10-04)

- **Summary:** `jib-plugin/src/Report.kt`. `JibBuild.containerize(target, nextStep)` prints `describe(...)` before the build and `describeResult(...)` after.
  - `Image` carries the origin note from `targetOrigin` (new `JibBuild.toOrigin`).
  - `Entrypoint` is the one Jib writes, taken from the build plan.
  - `Push auth` appears only for registry pushes, and describes the credential source by name.
  - Tarball paths are relative to the working directory, which is the project root under `./kotlin`; otherwise absolute.
- **Config commands:** `imageConfig` (ktor-plugin, also prints the `runDocker` command with variable names only) and `jibConfig` (jib-plugin). `JibBuild.describeConfig()` builds the plan without resolving base credentials, so it needs no Docker, network or token.
- **`loadImage`:** a second command for `publishImageToLocalRegistry`.
- **Cache:** `JibBuild.applicationCacheDir`, set by both plugins to `moduleCacheDir(outputDir, moduleName)` = `build/tasks/_<module>_jib-cache`.
- **Logging:** Jib's `WARN` events print as `Warning: …`, `ERROR` goes to stderr, `LIFECYCLE` stays as is. No separate logger object, since the plugins already prefix their own warnings.
- **`runDocker`:**
  - `--name <repositoryNameOf(module)>`;
  - on a non-zero exit, the error names `docker rm -f <name>` for a name clash.
  - The "listen on 0.0.0.0" heuristic is not done.
- **Tests:**
  - `jib-plugin/test/ReportTest.kt`: no values in the output, relative tar path, `docker load` and `docker run` hints, Docker client name.
  - `DefaultsTest`: `targetOrigin`, `moduleCacheDir`.
  - `DockerTest`: container name, cache and origin in `toBuild`.
  - 67 plugin tests pass.
- **Checked by hand with auth-demo:**
  - `imageConfig` printed the resolved configuration and the `runDocker` command.
  - `buildImage`: printed the relative tarball path, and the `docker load -i '…'` command it printed worked when pasted.
  - `loadImage`: produced the same digest (`sha256:476e4d68…`), reused `build/tasks/_auth-demo_jib-cache` and suggested `./kotlin do runDocker`.
  - `runDocker`: started a container named `auth-demo`, and `/health` answered.
