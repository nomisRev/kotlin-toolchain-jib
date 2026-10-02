# PROPOSED_FIX_0011: One resolved image configuration for both plugins

**Priority:** P1 (the largest architectural gap; both reviews agree)
**Touches:** `plugins/jib-plugin/src/*` (new `ImageSpec.kt`, `JibBuild.kt`), `plugins/ktor-plugin/src/settings.kt`, `plugins/ktor-plugin/src/Docker.kt`, both `plugin.yaml`s, `plugins/README.md`
**Depends on:** 0004–0009 (the shared engine should be correct before more users route through it)
**Unblocks:** 0012 (defaults are applied in the resolver introduced here), 0013 (reporting prints the resolved spec)

## Problem

`Docker.kt:114-127` builds a fresh `JibBuild` from `DockerSettings` alone:

```kotlin
return JibBuild(
    module = module,
    from = JibImage(customBaseImage ?: defaultBaseImage(imageJreVersion)),
    to = JibImage(localImageName),
    tags = listOf(imageTag),
    platforms = …,
    container = JibContainerConfig(environment = environment.image),
    allowInsecureRegistries = allowInsecureRegistries,
    workDir = outputDir,
)
```

So for Ktor users:

- **No JVM flags, `user`, labels, ports, volumes, working directory or entrypoint.** Render needs `JAVA_TOOL_OPTIONS` as a workaround (`render.yaml:23`).
- **No extra directories.** The jib tasks pick up `<module>/jib/`; the Ktor tasks ignore it.
- **No base-image credentials or Docker client settings.**
- **Enabling jib-plugin alongside ktor-plugin changes nothing for the Ktor tasks.** Yet `settings.kt:15` says "see the `jib-plugin` for the full Jib configuration". In the Gradle world, `jib { }` really does refine what `ktor { docker { } }` builds, so Gradle users expect the same here.

Validation also lives in two places: the Java version check only exists in ktor-plugin, and platform parsing only in ktor-plugin, so the two plugins behave differently.

## Constraint: no cross-plugin settings in 0.12.2

Checked in the 0.12.2 schema:

- `${module.*}` resolves to `ModuleDataForPlugin`: `name`, `rootDir`, `runtimeClasspath`, `compileClasspath`, `kotlinJavaSources`, `resources`, `jar`, `classes`, `self`, `settings`.
- `settings` is the built-in `Settings` schema: `jvm`, `java`, `kotlin`, `android`, `compose`, `junit`, `publishing`, `native`, `ktor`, `springBoot`, `lombok`, `internal`. It has **no `plugins` entry**.
- `${pluginSettings}` refers only to the plugin's own settings.

So ktor-plugin tasks **cannot read `jib-plugin`'s settings**. Also, per the comment in `JibBuild.kt:35`, `@Configurable` types can't be shared between plugins. If a later Toolchain release adds cross-plugin references, the design below still holds: only the source of the "advanced" values changes.

## Proposed design

```
             module.yaml
   ┌──────────────────┴──────────────────┐
ktor-plugin: docker { … , jib { … } }   jib-plugin: { from, to, container, … }
   │  (simple keys + advanced block)     │  (full Jib surface)
   ▼                                     ▼
 KtorSettings → ImageSpec           JibSettings → ImageSpec        (thin, mechanical mappers)
   └──────────────────┬──────────────────┘
                      ▼
      resolve(spec, ModuleFacts, target) : JibBuild   ← one place for defaults, precedence, validation
                      ▼
              JibBuild.containerize(target)           ← unchanged engine (after 0006–0009)
```

### 1. A plain, plugin-neutral spec (`jib-plugin/src/ImageSpec.kt`)

Every field is nullable, meaning "not set by the user". That's what makes precedence and the unset-versus-empty distinction (0012) possible.

```kotlin
/** What the user asked for, before defaults. `null` = not set. Shared by both plugins' settings mappers. */
data class ImageSpec(
    val baseImage: String? = null,
    val baseCredentials: RegistryCredentials = RegistryCredentials(),
    val javaVersion: Int? = null,               // ktor `jreVersion`
    val image: String? = null,                  // repository, without tag
    val tag: String? = null,
    val additionalTags: List<String>? = null,
    val targetCredentials: RegistryCredentials = RegistryCredentials(),
    val platforms: List<String>? = null,        // "os/arch"
    val container: ContainerSpec = ContainerSpec(),
    val extraDirectories: List<ExtraDirectory>? = null,
    val permissions: Map<String, String> = emptyMap(),
    val packaged: Boolean? = null,
    val allowInsecureRegistries: Boolean? = null,
    val dockerExecutable: String? = null,
    val dockerEnvironment: Map<String, String> = emptyMap(),
)

data class ContainerSpec(
    val mainClass: String? = null,
    val jvmFlags: List<String>? = null,
    val args: List<String>? = null,
    val entrypoint: List<String>? = null,
    val environment: Map<String, String>? = null,
    val ports: List<String>? = null,
    val volumes: List<String>? = null,
    val labels: Map<String, String>? = null,
    val user: String? = null,
    val workingDirectory: String? = null,
    val appRoot: String? = null,
    val extraClasspath: List<String>? = null,
    val expandClasspathDependencies: Boolean? = null,
    val format: ImageFormat? = null,
    val filesModificationTime: String? = null,
    val creationTime: String? = null,
)

/** Facts from `${module.*}`, the same for every task. */
data class ModuleFacts(
    val name: String,
    val rootDir: Path,
    val outputs: ModuleOutputs,
    val jdkVersion: Int,
    val javaRelease: Int?,
    val version: String?,          // 0012: ${module.settings.publishing.version}
)
```

### 2. One resolver

The resolver merges specs field by field. The later spec wins only where it's non-null, and two explicit values that conflict raise an error.

```kotlin
/** Merges [layers] left to right (later wins where non-null), applies defaults, validates. */
fun resolve(facts: ModuleFacts, workDir: Path, vararg layers: ImageSpec): JibBuild {
    val spec = layers.reduce(ImageSpec::overriddenBy)
    val runtime = resolveRuntime(spec, facts)            // shared Java version check (moved from Docker.kt)
    return JibBuild(
        module = facts.outputs,
        from = JibImage(spec.baseImage ?: defaultBaseImage(runtime), spec.baseCredentials),
        to = JibImage(spec.image ?: facts.name, spec.targetCredentials),   // naming rules arrive in 0012
        tags = spec.additionalTags.orEmpty(),
        platforms = spec.platforms.orEmpty().map(::parsePlatform),         // single parser, moved from Docker.kt
        container = spec.container.withDefaults(),
        extraDirectories = spec.extraDirectories
            ?: listOfNotNull(facts.rootDir.resolve("jib").takeIf { it.isDirectory() }?.let(::ExtraDirectory)),
        permissions = spec.permissions,
        packaged = spec.packaged ?: false,
        allowInsecureRegistries = spec.allowInsecureRegistries ?: false,
        workDir = workDir,
    )
}

private fun ImageSpec.overriddenBy(other: ImageSpec) = ImageSpec(
    baseImage = conflictFree("base image", baseImage, other.baseImage),
    javaVersion = other.javaVersion ?: javaVersion,
    container = container.overriddenBy(other.container),
    // …one line per field, same pattern…
)

/** Same value twice is fine; two different explicit values is a configuration error. */
private fun <T : Any> conflictFree(what: String, a: T?, b: T?): T? {
    require(a == null || b == null || a == b) { "Conflicting $what: '$a' and '$b'. Set it in one place only." }
    return b ?: a
}
```

Use `conflictFree` for settings that exist in both the simple and advanced form: `docker.customBaseImage` vs `docker.jib.from.image`, `docker.environment.image` vs `docker.jib.container.environment`, and so on. For lists and maps that users naturally split across places (`environment`, `labels`), merging can be more useful than raising an error. Decide per field and document the choice in the KDoc.

#### Open question (decide when we start this fix): two ways to set image `ENV`

After 0004, ktor-plugin sets image `ENV` through `docker.environment.image`. The advanced block adds `docker.jib.container.environment`, which means the same thing. Options:

| Option | Behaviour |
|---|---|
| **Merge, fail on conflict** (suggested) | The two maps are combined. The same key with *different* values is an error naming both settings; the same key with the same value is fine. |
| Error if both are set | Simplest rule, but users can't split, say, `HOST` (simple key) and tuning variables (advanced block). |
| Advanced block wins | Matches the general "later layer wins" precedence, but silently drops a value the user wrote. |

Whichever option you pick, `docker.environment.run` and `docker.environment.host` stay **out of `ImageSpec`**. They only describe the `runDocker` container, never the image, so they must not reach the shared resolver or jib-plugin.

### 3. ktor-plugin: simple keys plus an advanced `jib` block

Ktor users keep the familiar Ktor Gradle keys and gain a nested `jib:` block that mirrors jib-plugin's settings tree:

```kotlin
@Configurable
interface DockerSettings {
    // …existing simple keys (jreVersion, imageTag, localImageName, customBaseImage, platforms, externalRegistry, …)…

    /**
     * Advanced Jib configuration for these tasks; same keys and meaning as the `jib-plugin` settings.
     * Simple keys above and their `jib` equivalents must not disagree.
     */
    val jib: KtorJibSettings
}

/** Mirror of `JibSettings` minus what `docker` already covers (`to`). Kept in sync by a test (0015). */
@Configurable
interface KtorJibSettings {
    val from: KtorBaseImageSettings
    val container: KtorContainerSettings
    val extraDirectories: KtorExtraDirectoriesSettings
    val dockerClient: KtorDockerClientSettings
    val containerizingMode: KtorContainerizingMode?
}
```

Each `Ktor*` interface repeats its jib-plugin counterpart property for property. The duplication is mechanical and stays in the settings layer, and a reflection test in 0015 catches drift. The mapping is one function per plugin:

```kotlin
// ktor-plugin
internal fun DockerSettings.toSpec(): ImageSpec = ImageSpec(
    baseImage = customBaseImage,
    javaVersion = jreVersion,
    image = localImageName,
    tag = imageTag,
    platforms = platforms,
    allowInsecureRegistries = allowInsecureRegistries,
    container = ContainerSpec(environment = environment.image),   // run/host stay out: they're runDocker-only
)
internal fun KtorJibSettings.toSpec(): ImageSpec = /* field-for-field, like jib-plugin's JibSettings.toSpec() */

// task action
val build = resolve(facts, outputDir, docker.toSpec(), docker.jib.toSpec())
```

### 4. Resulting module.yaml for Ktor users

```yaml
plugins:
  ktor-plugin:
    enabled: true
    docker:
      imageTag: 1.0.1
      environment:
        image: { HOST: 0.0.0.0 }
        host: { JWT_SECRET: JWT_SECRET }
      externalRegistry: { namespace: vergauwensimon, project: avans-college-auth }
      jib:                                   # optional, only for advanced needs
        container:
          jvmFlags: [-XX:MaxRAMPercentage=75]
          user: "1000:1000"
        extraDirectories:
          permissions: { /app/data: "777" }
```

This replaces the `JAVA_TOOL_OPTIONS` workaround in `render.yaml` with flags baked into the entrypoint. Keep `JAVA_TOOL_OPTIONS` there only for host-specific overrides.

### 5. Guidance on enabling both plugins

`plugins/README.md`:

> **Ktor application?** Enable only `ktor-plugin`. Put advanced Jib options under `docker.jib`.
> **Any other JVM application?** Enable `jib-plugin`.
> Enabling both is allowed, but the two command families are configured independently.

## Migration

- Existing ktor-plugin configs keep working: every new key is optional.
- The `settings.kt:15` sentence "see the `jib-plugin` for the full Jib configuration" becomes "see `docker.jib`".
- The Ktor tasks now also pick up `<module>/jib/` as extra files, as the jib tasks already do. That's a behaviour change for anyone with such a folder. Call it out in the README.

## Verification

- Unit test: `resolve(facts, dir, ImageSpec(baseImage = "a"), ImageSpec(baseImage = "b"))` → fails with "Conflicting base image".
- Unit test: ktor `jib.container.jvmFlags` appear in the entrypoint of a `buildImage` tar.
- Unit test (0015): `KtorJibSettings` and `JibSettings` expose the same property names, recursively, minus the documented exclusions.
- auth-demo before and after: identical `config.json` apart from intended changes (compare the scratch build's tar).
