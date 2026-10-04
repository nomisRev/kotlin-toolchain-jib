# PROPOSED_FIX_0011: Give ktor-plugin the same image DSL as jib-plugin

**Priority:** P1 (Ktor users can't configure most of the image today)
**Touches:** `plugins/ktor-plugin/src/settings.kt`, `plugins/ktor-plugin/src/Docker.kt`, `plugins/ktor-plugin/plugin.yaml`, `plugins/ktor-plugin/test/DockerTest.kt`, `plugins/README.md`, `auth-demo/module.yaml`, `auth-demo/render.yaml`
**Depends on:** 0004–0009 (done)
**Unblocks:** 0012 (Jib's naming and tagging rules then apply to both plugins), 0013 (reporting)

Overview page with the full feature comparison and registry examples: https://claude.ai/artifact/9LbC6zWWtCMPnv6AwMsWmA

## Goal

The two plugins should look the same in `module.yaml`: same names, same nesting, same meaning. They don't share settings code or a resolver; each plugin maps its own settings onto `JibBuild` (as `Jib.kt:103-160` already does for jib-plugin).

This replaces the earlier design (a shared `ImageSpec`, a layered `resolve()`, and a nested `docker.jib` block with conflict rules). With one key per value, there are no conflicts to resolve.

## Problem

`Docker.kt:156-183` builds the image from a handful of Ktor Gradle keys. Ktor users can't set JVM flags, user, labels, ports, volumes, working directory, entrypoint, extra directories, base-image credentials or the Docker client. Render needs `JAVA_TOOL_OPTIONS` as a workaround (`render.yaml:16`). The KDoc at `settings.kt:15` points to jib-plugin "for the full Jib configuration", but enabling jib-plugin changes nothing for the Ktor tasks.

## Verified constraints (Kotlin Toolchain 0.12.2)

Checked in the working tree on 2026-10-04, then reverted:

- **No shared settings types.** A ktor-plugin setting typed `io.ktor.toolchain.jib.ContainerSettings` fails: "`@Configurable` interface (must be declared in the same source directory)". Enums from jib-plugin (`ImageFormatSetting`) fail the same way. ktor-plugin needs its own copies.
- **Copies work end to end.** `docker.container.jvmFlags: [-XX:MaxRAMPercentage=75]` reached the `buildImage` tar entrypoint: `java -XX:MaxRAMPercentage=75 -cp @/app/jib-classpath-file college.ServerKt`. A local enum (`format: OCI`) and a permissions map also arrived.
- **Path-holding settings must be task inputs or outputs.** Once `docker` contains a `Path` (via `extraDirectories`), the task parameter has to be `@Input` or `@Output`. Nested references such as `${pluginSettings.docker.extraDirectories}` resolve, so blocks are passed separately, as jib-plugin does (`extraDirectories` as `@Input`, `outputPaths` as `@Output`).
- **`List<T>?` arrives as `null` when unset.**
- **`${module.settings.publishing.version}`** is `null` by default; when set (without `publishing.enabled`) it reaches the task.

## Decisions (2026-10-04)

1. **Tags follow Jib, plus the version for an untagged `to.image`.** First decided as "follow Jib exactly" (untagged means `latest`), then revised the same day: Gradle builds interpolate `project.version` into `to.image`, but `module.yaml` can't ("References are not yet supported in this file", verified). So an untagged `to.image` gets `settings.publishing.version`, else `latest`. Details in 0012.
2. **`jreVersion` stays at `docker.jreVersion`**, so the `from` block is identical to jib-plugin's. No test compares the two settings trees; they're kept aligned by hand.
3. **`run.ports` uses Docker's `-p` strings** (`"8081:8080"`, `"5000:5000/udp"`). Unset means `8080:8080`; `[]` means none.
4. **Rename outright.** No deprecated aliases for the old keys.
5. **No registry shortcuts** like Ktor Gradle's `dockerHub()` / `googleContainerRegistry()`. A full `to.image` covers every registry, and `gcr.io` is deprecated.

## Proposed settings

```yaml
plugins:
  ktor-plugin:
    docker:
      jreVersion:                 # Ktor only. Default: module JDK. Picks eclipse-temurin:<n>-jre; checked against jvm.release
      from:                       # same as jib-plugin
        image:
        auth: { username, passwordFromHost }
        credHelper: { helper, environment }
        platforms: [{ os, architecture }]
      to:                         # same as jib-plugin; used by every task, publishImage requires image
        image:
        tags: []
        auth: { username, passwordFromHost }
        credHelper: { helper, environment }
      container:                  # same as jib-plugin (16 keys)
      extraDirectories: { paths, permissions }
      dockerClient: { executable, environment }   # also used for `docker run`
      outputPaths: { digest, imageId, imageJson, tar }
      allowInsecureRegistries: false
      containerizingMode: exploded
      run:                        # Ktor only: runDocker
        ports: ["8080:8080"]
        environment: {}           # set on the runDocker container only
        environmentFromHost: {}   # container name: host variable name
```

Key mapping from today:

| Today | Proposed |
|---|---|
| `customBaseImage` | `from.image` |
| `platforms: [linux/amd64]` | `from.platforms: [{ os: linux, architecture: amd64 }]` |
| `localImageName`, `imageTag` | `to.image` (tag inside the reference) |
| `externalRegistry.{hostname, namespace, project}` | `to.image` |
| `externalRegistry.{username, passwordFromHost}` | `to.auth` |
| `externalRegistry.credHelper` | `to.credHelper.helper` |
| `environment.image` | `container.environment` |
| `environment.run` | `run.environment` |
| `environment.host` | `run.environmentFromHost` |
| `portMappings: [{outsideDocker, insideDocker, protocol}]` | `run.ports: ["8080:8080/tcp"]` |
| `jreVersion`, `allowInsecureRegistries` | unchanged |

Behaviour that follows from one `to` for all tasks (as Jib uses one `to` for `jib`, `jibDockerBuild` and `jibBuildTar`):

- `buildImage`, `publishImageToLocalRegistry` and `runDocker` use `to.image`, or `<module>`; either way tagged as in 0012.
- `publishImage` requires `to.image`; without it, it fails before any network access with an example such as `docker.io/<user>/<module>`.
- No implicit `latest` tag: list it in `to.tags` to move it on every push.

## Implementation

### settings.kt

Copy jib-plugin's interfaces into ktor-plugin with identical property names, types, defaults and KDoc: `BaseImageSettings`, `TargetImageSettings`, `AuthSettings`, `CredHelperSettings`, `PlatformSettings`, `ContainerSettings`, `ExtraDirectoriesSettings`, `ExtraDirectorySettings`, `DockerClientSettings`, `OutputPathsSettings`, `ContainerizingModeSetting`, `ImageFormatSetting`. They live in package `io.ktor.toolchain`, so the names don't clash. Add:

```kotlin
@Configurable
interface DockerSettings {
    /** The JRE version of the default base image, and the version the Java check assumes for a custom one. Defaults to the module JDK version. */
    val jreVersion: Int?
    val from: BaseImageSettings
    val to: TargetImageSettings
    val container: ContainerSettings
    val extraDirectories: ExtraDirectoriesSettings
    val dockerClient: DockerClientSettings
    val outputPaths: OutputPathsSettings
    val allowInsecureRegistries: Boolean
        get() = false
    val containerizingMode: ContainerizingModeSetting
        get() = ContainerizingModeSetting.Exploded
    /** Only for the container `runDocker` starts; nothing here is stored in the image. */
    val run: RunSettings
}

@Configurable
interface RunSettings {
    /** `docker run -p` mappings such as `8081:8080` or `5000:5000/udp`. Unset: `8080:8080`. `[]`: none. */
    val ports: List<String>?
    /** Set on the `runDocker` container only. Committed with `module.yaml`, so no secrets. */
    val environment: Map<String, String>
        get() = emptyMap()
    /** Container variable name to host variable name, e.g. `DB_PASSWORD: AVANS_DB_PASSWORD`. The way to pass secrets. */
    val environmentFromHost: Map<String, String>
        get() = emptyMap()
}
```

Update the `KtorSettings.docker` KDoc (`settings.kt:15`): "Same keys as the `jib-plugin` settings, plus `jreVersion` and `run`."

### plugin.yaml and Docker.kt

Pass the blocks separately, as `jib-plugin/plugin.yaml` does:

```yaml
  buildImage:
    action: !io.ktor.toolchain.buildImage
      runtimeClasspath: ${module.runtimeClasspath}
      jar: ${module.jar}
      classes: ${module.classes}
      resources: ${module.resources}
      extraDirectory: ${module.rootDir}/jib
      jreVersion: ${pluginSettings.docker.jreVersion}
      from: ${pluginSettings.docker.from}
      to: ${pluginSettings.docker.to}
      container: ${pluginSettings.docker.container}
      extraDirectories: ${pluginSettings.docker.extraDirectories}
      outputPaths: ${pluginSettings.docker.outputPaths}
      allowInsecureRegistries: ${pluginSettings.docker.allowInsecureRegistries}
      containerizingMode: ${pluginSettings.docker.containerizingMode}
      moduleName: ${module.name}
      moduleVersion: ${module.settings.publishing.version}
      moduleJdkVersion: ${module.settings.jvm.jdk.version}
      moduleJavaRelease: ${module.settings.jvm.release}
      outputDir: ${taskOutputDir}
```

`publishImageToLocalRegistry` and `runDocker` also get `dockerClient: ${pluginSettings.docker.dockerClient}`; `runDocker` gets `run: ${pluginSettings.docker.run}`.

`Docker.kt`:

- **`toBuild`:** a field-for-field copy, modelled on jib-plugin's `JibSettingsValues.toBuild` (`Jib.kt:103-160`). The base image defaults to `defaultBaseImage(jreVersion ?: moduleJdkVersion)`. The Java check (`Docker.kt:164-167`) stays, and its message names `docker.jreVersion`. Platforms come from `from.platforms`, so the string parser at `Docker.kt:174-178` goes. The `<module>/jib` extra directory default is the same as jib-plugin's.
- **`publishImage`:** `requireNotNull(to.image)` replaces the `externalRegistry` check and the `.copy(to = …)` (`Docker.kt:64-70`).
- **`publishImageToLocalRegistry` and `runDocker`:** use `JibTarget.DockerDaemon(dockerClient.executable, dockerClient.environment)`.
- **`runDocker`:**
  - reads `run.environment` / `run.environmentFromHost` (renaming the parameters of `resolveRunEnvironment`);
  - runs the image reference that was actually built;
  - uses `dockerClient.executable ?: "docker"` with `dockerClient.environment` for `docker run`;
  - publishes `run.ports ?: listOf("8080:8080")`.

### Tests

Rewrite the `DockerTest` fixture for the new interfaces. Cover:

- the default base image from `jreVersion` / the JDK, and the Java check;
- `from.platforms`;
- `container` fields reaching `JibContainerConfig`;
- `publishImage` without `to.image` failing;
- `run.ports` unset vs `[]`;
- `run.environment` vs `run.environmentFromHost`.

No test compares the two settings trees.

### auth-demo

```yaml
settings:
  publishing:
    version: 1.0.1  # also the image tag; keep in sync with image.url in render.yaml

plugins:
  ktor-plugin:
    enabled: true
    docker:
      to:
        image: docker.io/vergauwensimon/avans-college-auth
      container:
        environment: { HOST: 0.0.0.0 }
      run:
        environmentFromHost: { JWT_SECRET: JWT_SECRET }
```

- **Dropped keys:** `jreVersion: 25` and `platforms: [linux/amd64]` are the defaults.
- **No `latest` tag any more.** `render.yaml` pins `1.0.1`, so Render is unaffected.
- **`runDocker` runs the full reference** `docker.io/vergauwensimon/avans-college-auth:1.0.1` from the local daemon, as Jib's `jibDockerBuild` would.
- **JVM flags:** `render.yaml`'s `JAVA_TOOL_OPTIONS` (`-Xmx256m -XX:MaxDirectMemorySize=64m`) sizes the JVM for Render's free plan, so it stays there as a host-specific setting.

auth-demo is live-coding space: edit `module.yaml` only, and don't run formatters on its sources.

### README

Lead with the shared shape:

> `ktor-plugin`'s `docker` block uses the same keys as `jib-plugin`, plus `jreVersion` and `run`. Copy a `docker` block without `run` under `jib-plugin` and it builds the same image.

Then cover:

- **Behaviour changes:** no implicit `latest`; the default image name is the module name; the Ktor tasks now pick up `<module>/jib/`.
- **Auth methods**, in Jib's order:
  1. `auth` / `credHelper`
  2. the Docker config
  3. built-in helpers for `gcr.io` and ECR
  4. Google Application Default Credentials
- **Registry examples:** Docker Hub, GHCR, GitLab, Artifact Registry, ECR and `localhost:5000`. Take them from the overview page.

## Verification

- `./kotlin check` passes.
- auth-demo `buildImage`:
  - the tar's `manifest.json` `RepoTags` is `["vergauwensimon/avans-college-auth:1.0.1"]` (Jib drops `docker.io/`);
  - `config.json` has `Env` with `HOST=0.0.0.0`;
  - apart from the dropped `latest` tag, the image is identical to the one built before the change.
- With `container.jvmFlags` set, the entrypoint contains the flags (as in the experiment).
- `publishImage` with `to.image` removed fails before any network access.
- `runDocker` prints `docker run --rm -p 8080:8080 -e JWT_SECRET docker.io/vergauwensimon/avans-college-auth:1.0.1`.

## Implementation (2026-10-04)

Implemented as described, together with 0012.

- **jib-plugin:** naming rules in `src/Defaults.kt` (`repositoryNameOf`, `targetReference`, `requirePushTarget`, `extraDirectoriesOrDefault`), used by both plugins. `to.image` and `from.image` KDoc gained the tag and base-freshness notes (0014 step 3).
- **ktor-plugin:**
  - `src/settings.kt` holds `DockerSettings`, `RunSettings` and copies of jib-plugin's interfaces.
  - `src/Docker.kt` maps them in `ImageSettingsValues.toBuild`.
  - `buildImage` honours `outputPaths.tar`.
  - `runDocker` runs the built reference with `dockerClient` and `run.*`.
- **Tests:** `jib-plugin/test/DefaultsTest.kt` (new); `JibSettingsTest` and `ktor-plugin/test/DockerTest.kt` updated. 60 plugin tests pass.
- **Checked by hand:**
  - `./kotlin do buildImage`: RepoTags `vergauwensimon/avans-college-auth:1.0.1`, `Env` contains `HOST=0.0.0.0`, entrypoint unchanged.
  - With `container.jvmFlags` set temporarily, the flags were in the entrypoint.
  - `./kotlin do runDocker` printed `docker run --rm -p 8080:8080 -e JWT_SECRET docker.io/vergauwensimon/avans-college-auth:1.0.1`, and `/health` answered.
  - `./kotlin check` fails on two auth-demo application tests (`429` instead of `401`; JWT claim set); they fail the same way with the old configuration.
- **Review fixes:**
  - `run.environment` / `run.environmentFromHost` names starting with `DOCKER_`, or present in `dockerClient.environment`, are rejected: their values travel in the `docker` CLI's environment and would reconfigure the CLI.
  - `runPorts` is a tested helper.
  - `repositoryNameOf` collapses invalid separator runs (`my..app` → `my-app`).
  - A digest in `to.image` is rejected, because a target's digest is only known after the build.
  - The README states that a custom `from.image` needs `jreVersion` for the Java check to mean anything.
