# PROPOSED_FIX_0012: Jib's defaults for image name, tag and push target

**Priority:** P2
**Touches:** new `plugins/jib-plugin/src/Defaults.kt`, `plugins/jib-plugin/src/Jib.kt`, `plugins/jib-plugin/src/settings.kt`, both `plugin.yaml`s, `plugins/ktor-plugin/src/Docker.kt`, `plugins/README.md`
**Depends on:** 0011 (ktor-plugin gets the same `to` block as jib-plugin)
**Unblocks:** 0013 (reports the resolved values)

## Principle

Both plugins follow the Jib Gradle plugin's defaults, with one addition for the version (section 2). After 0011 they have the same `from`/`to` settings, so one set of rules covers both. Each plugin applies them in its own `toBuild`, through the shared functions in jib-plugin's `Defaults.kt`.

## How versions resolve

Checked in Jib Gradle plugin 3.5.2 bytecode (`ConfigurationPropertyValidator.getGeneratedTargetDockerTag`, `PluginConfigurationProcessor`, `BuildImageTask`) and Ktor Gradle plugin 3.5.2 sources.

**Jib Gradle, `jib` (push):**
1. Fail if `to.image` is empty ("Missing target image parameter").
2. Use `to.image` as written; no tag means `latest`. `project.version` is never read.
3. Add `to.tags`.

**Jib Gradle, `jibDockerBuild` / `jibBuildTar`:**
1. Tag = `latest` if `project.version` is `"unspecified"`, otherwise the version.
2. `to.image` empty: `<project.name>:<tag>`, logged as a generated reference.
3. `to.image` set: used as written; no tag means `latest`.
4. Add `to.tags`.

Gradle builds usually write the version into the reference themselves: `to { image = "…:${project.version}" }`.

**Ktor Gradle:**
1. `to.image` = `localImageName` (local tasks) or the registry name (`publishImage`), untagged, so `latest`.
2. `imageTag` (default `latest`) is added to `to.tags`.
3. `project.version` is never read; users write `imageTag.set(version.toString())`.

**Both Toolchain plugins (this fix):**
1. `to.image` with a tag or digest is used as is.
2. Otherwise the tag is `settings.publishing.version`, or `latest` when the module has no version.
3. Without `to.image`, the repository is the module name, made Docker-safe (`repositoryNameOf`).
4. Add `to.tags`. Nothing is added implicitly.
5. The push tasks (`jib`, `publishImage`) require `to.image`.

Step 2 is the one difference from Jib. `module.yaml` has no string interpolation ("References are not yet supported in this file", verified 2026-10-04), so without it a pushed image could never follow the module version. It's what a typical Gradle build script produces. `settings.publishing.version` is `null` by default and reaches the task without `publishing.enabled` (verified).

| | Jib Gradle | Ktor Gradle | Before | After (both plugins) |
|---|---|---|---|---|
| Image name | project name | `ktor-docker-image` | jib: module name · ktor: `ktor-docker-image` | module name |
| Tag, `to.image` unset | project version, else `latest` | `latest` + `imageTag` | jib: `latest` · ktor: `latest` + `imageTag` | module version, else `latest` |
| Tag, `to.image` without tag | `latest` | — | `latest` | module version, else `latest` |
| Extra tags | `to.tags` | `latest` always | jib: `to.tags` · ktor: `latest` always | `to.tags`, nothing implicit |
| Push without a target | fails | requires `externalRegistry` | jib: pushes to `docker.io/library/<module>` | fails, with an example |

## Changes

```kotlin
// jib-plugin/src/Defaults.kt
fun repositoryNameOf(moduleName: String): String                                        // "My App" -> "my-app"
fun targetReference(image: String?, moduleName: String, moduleVersion: String?): String // the rules above
fun requirePushTarget(image: String?, moduleName: String, setting: String): String      // "to.image" / "docker.to.image"
fun extraDirectoriesOrDefault(paths: List<ExtraDirectory>?, defaultDirectory: Path): List<ExtraDirectory>
```

- **Version tag check:** a version that isn't a valid tag (`1.0.1+build.5`) fails with a hint to put a tag in `to.image`.
- **Registry ports:** a `:` before the last `/` is a registry port, not a tag (`localhost:5000/app` gets the version tag).
- **Unset vs. empty:** `extraDirectories.paths` is nullable in both plugins. Unset means the module's `jib` folder; `[]` means none. `List<T>?` arrives as `null` when unset (verified). ktor's `run.ports` follows the same rule (0011).
- **`moduleVersion`:** both `plugin.yaml`s pass `moduleVersion: ${module.settings.publishing.version}` to every task.

## Not done

- **`native` platform value.** It was optional; not needed for any current user.
- **Exposing a default port, and default OCI labels.** Neither upstream plugin does either. Users set `container.ports` / `container.labels`.
- **A Java runtime check in jib-plugin.** jib-plugin's default base uses the module JDK version, which is never below the release.

## Implementation (2026-10-04)

Implemented with 0011.

- **Tests:**
  - `jib-plugin/test/DefaultsTest.kt`: names, version vs. explicit tag vs. digest, registry port, invalid version, push target.
  - `JibSettingsTest`: version tagging, `paths: []`.
  - ktor `DockerTest`: the same rules through `ImageSettingsValues.toBuild`.
- **auth-demo:** declares `settings.publishing.version: 1.0.1` and an untagged `to.image`. `buildImage` produced `vergauwensimon/avans-college-auth:1.0.1`; after a temporary bump to `1.0.2`, the rebuilt tar was tagged `:1.0.2`.
