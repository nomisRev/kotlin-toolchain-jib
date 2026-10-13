# PROPOSED_FIX_0010: Classify project dependencies without guessing the build layout

**Status:** open; coordinate with [0023](PROPOSED_FIX_0023.md) plan extraction, without adding public layer-classification settings

**Priority:** P3 (affects layer caching only; the image is still correct)
**Touches:** `plugins/jib-plugin/src/JibBuild.kt`
**Depends on:** 0007 (the classpath no longer depends on which layer a JAR is in), 0008 (step 1 tells you what local-module entries look like)
**Unblocks:** nothing; it's a self-contained improvement

## Problem

`JibBuild.kt:153-156`:

```kotlin
// Outputs of other modules live in the build directory next to the module JAR (`build/tasks/<task>/<jar>`).
val buildDir = module.jar.parent.parent.parent
val (projectDependencies, externalDependencies) = dependencies.partition { it.startsWith(buildDir) }
val (snapshotDependencies, releaseDependencies) = externalDependencies.partition { "SNAPSHOT" in it.name }
```

- `parent.parent.parent` hard-codes the Toolchain's internal layout. If the layout changes, every sibling-module JAR is treated as an external dependency. Nothing fails. Sibling modules just land in the "release dependencies" layer, which then changes on every code edit, so Jib re-uploads the large dependency layer on every push.
- `"SNAPSHOT" in it.name` checks the file name. Some repositories resolve snapshots to timestamped names (`lib-1.0-20260101.123456-3.jar`), which contain no `SNAPSHOT`. Those go into the release layer and churn it the same way.

## What the 0.12.2 API offers

Checked with `javap` against `amper-extensibility-api-jvm.jar`:

```kotlin
interface Classpath { val dependencies: List<Dependency>; val resolvedFiles: List<Path>; val scope: ResolutionScope }
interface Dependency.Local : Dependency { val modulePath: Path }
interface Dependency.Maven : Dependency { val groupId: String; val artifactId: String; val version: String; val classifier: String?; val packagingType: String? }
```

`dependencies` lists the **declared** dependencies. `resolvedFiles` lists every **resolved** file, including transitive ones. There's no mapping from a file to the dependency that produced it. So there's no fully typed classification yet.

## Proposed solution

Make the heuristic robust and self-checking now. Ask the Toolchain team for typed provenance as the real fix.

### 1. Anchor on a directory the plugin owns

The task's own `outputDir` (`${taskOutputDir}`) is currently `<build>/tasks/<task-name>`. That's still a layout assumption, but it concerns a directory the plugin is handed directly, not where some other task put the JAR. Derive the build root from it and verify the assumption instead of trusting it:

```kotlin
/** `<build>/tasks/<task>` → `<build>`. Verified against the module JAR, which the Toolchain also places under `<build>`. */
private fun JibBuild.buildRoot(): Path? {
    val candidate = workDir.parent?.parent ?: return null
    return candidate.takeIf { module.jar.startsWith(it) }
        ?: null.also { log.warn("Unrecognised build layout; project dependencies share the dependency layer (slower pushes)") }
}
```

If the check fails, fall back to "no project dependencies". The image stays correct and only caching gets worse. The warning makes the regression visible instead of silent.

### 2. Snapshot detection by version, not file name

```kotlin
private val SNAPSHOT_VERSION = Regex("""-SNAPSHOT|-\d{8}\.\d{6}-\d+""")

private fun isSnapshot(file: Path) = SNAPSHOT_VERSION.containsMatchIn(file.name) ||
    // Maven layout: …/<artifactId>/<version>/<file>
    file.parent?.name?.endsWith("-SNAPSHOT") == true
```

### 3. Use declared local modules as a cross-check

`Dependency.Local.modulePath` tells you which modules should contribute files. Pass `runtimeClasspath.dependencies` into `ModuleOutputs`, and warn if there are local dependencies but nothing was classified as a project dependency:

```kotlin
if (module.localModules.isNotEmpty() && projectDependencies.isEmpty()) {
    log.warn("Module depends on ${module.localModules.joinToString { it.fileName.toString() }} but no project dependency JARs were found; check the build layout")
}
```

### 4. Toolchain feature request

File an issue asking for one of these:

- a `Classpath.entries: List<Pair<Dependency, Path>>` mapping
- separate `${module.runtimeClasspath.local}` / `.external` references

Either would let `JibBuild` drop the heuristics entirely.

Checked exhaustively on 0.12.2 (2026-10-02): `amper-extensibility-api-jvm.jar` has 22 types, and none maps a resolved
file to its dependency. `Classpath` = `dependencies` (declared only) + `resolvedFiles` + `scope`.
`CompilationArtifact`/`ModuleSources` carry a `from: Dependency.Local`, but only for the module itself (`${module.jar}`). `plugin.yaml` can't
loop over dependencies to build one per module. `${project.*}` (`ProjectDataForPlugin`) only has `rootDir`, so there's no
module list either. Internally the Toolchain does know (`TaskFromPluginDescription.ClasspathRequest` has
`localDependencies` and `externalDependencies`), but that isn't exposed. For comparison, both Jib plugins classify
project dependencies from build-tool data: Gradle via `ProjectComponentIdentifier`, Maven via the reactor projects. Gradle detects
snapshots by file name (`contains("SNAPSHOT")`), Maven by `artifact.isSnapshot()`.

## Verification

- Two-module scratch project (`app` depends on `lib`): the built image has a separate "project dependencies" layer containing `lib.jar`. Change a line in `lib`, rebuild, and only that layer's digest changes. The "dependencies" layer digest stays the same.
- auth-demo: unchanged layers, compared with the scratch build's `manifest.json` (no local module dependencies).
- Unit test (0015): `isSnapshot` returns true for `x-1.0-SNAPSHOT.jar`, `x-1.0-20260101.123456-3.jar`, and `…/1.0-SNAPSHOT/x.jar`, and false for `x-1.0.jar`.
