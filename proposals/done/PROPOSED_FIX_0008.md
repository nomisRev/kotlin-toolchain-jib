# PROPOSED_FIX_0008: Fail on missing runtime classpath entries instead of dropping them

**Status:** implemented (`runtimeDependencies()` in `JibBuild.kt`, as in step 2; step 1 found no legitimate missing entries)
**Priority:** P2 (reproduced: a nonexistent dependency is silently omitted)
**Touches:** `plugins/jib-plugin/src/JibBuild.kt`
**Depends on:** 0007 (its `placementOf` already errors on files that weren't placed; this fix moves the check earlier, with a better message)
**Unblocks:** 0010

## Problem

`JibBuild.kt:152`:

```kotlin
val dependencies = module.runtimeClasspath.filter { it != module.jar && it.exists() }
```

Any resolved runtime-classpath entry that doesn't exist on disk is silently dropped. The image builds, and the container fails later with `ClassNotFoundException` or `NoClassDefFoundError`, far from the cause. Your teammate confirmed that the build plan accepts a missing dependency without reporting it.

## Step 1: find out why the filter exists (do this first)

Someone added `it.exists()` on purpose. Before making missing entries fatal, check whether the Toolchain legitimately puts paths that don't exist on the runtime classpath. Likely candidates are an output directory of a module with no resources or no classes, or a placeholder for a dependency without an artifact. If it does, a blanket error would break normal builds.

A temporary diagnostic, run against auth-demo and a two-module scratch project (`app` depends on `lib`; `lib` has no resources):

```kotlin
module.runtimeClasspath.forEach { entry ->
    val kind = when {
        !entry.exists() -> "MISSING"
        entry.isDirectory() -> "DIR"
        else -> "FILE"
    }
    println("classpath: $kind $entry")
}
```

What you find decides the rule:

| Observation | Rule |
|---|---|
| No missing entries in any scenario | Fail on every missing entry (step 2 as written) |
| Missing entries are always empty output directories of local modules | Skip missing **directories** under the build directory and fail on everything else, especially JARs |
| Local modules appear as class **directories**, not JARs | Also handle directories explicitly. `JavaContainerBuilder.addProjectDependencies` expects files. Add them as their own classes layer, or fail with a clear message ("project dependencies must be JARs") |

## Step 2: validate up front

```kotlin
/** Runtime dependencies of the module, excluding its own JAR. Every entry must exist: an image without it fails at runtime. */
private fun JibBuild.runtimeDependencies(): List<Path> {
    val entries = module.runtimeClasspath.filter { it != module.jar }
    val missing = entries.filterNot { it.exists() } // narrow per step 1 if needed
    require(missing.isEmpty()) {
        buildString {
            appendLine("The runtime classpath of the module references files that do not exist:")
            missing.forEach { appendLine("  - $it") }
            append("The image would fail at runtime with missing classes. Rebuild with './kotlin build'; if this persists, report it as a Toolchain issue.")
        }
    }
    return entries
}
```

Call it once in `containerBuilder()`, replacing the filter:

```kotlin
val dependencies = runtimeDependencies()
```

0007's `placementOf` keeps its own `error("Bug: …")` as a second line of defence. That one should then only fire on a genuine plugin bug.

## Why fail and not warn

A warning scrolls past. An image with missing classes looks fine until a specific code path runs in production, possibly days later. The task's whole contract is "this image runs your application", so a missing runtime file breaks that contract.

## Verification

- Unit test (0015): `ModuleOutputs(runtimeClasspath = listOf(existing, Path.of("/nope/missing.jar")), …)` → the build fails, and the message contains `/nope/missing.jar`.
- auth-demo builds unchanged.
- The two-module scratch project from step 1 builds, or fails with the documented message if step 1 found directories.

## Implementation notes

Step 1 result (temporary diagnostic in a scratch copy on 0.12.2): every `resolvedFiles` entry existed and was a regular
file in all scenarios, so the first rule applies: fail on every missing entry.

| Module | Entries | Notes |
|---|---|---|
| auth-demo (ktor-plugin) | 90 FILE | |
| `probe` (`main.kt`, ktor-plugin) | 3 FILE | own JAR, stdlib, annotations |
| `withentry`, `nomain` (`jvm/lib`) | 3 FILE each | |
| `app2` → `lib2` (no resources) → `lib3` | 5 FILE | local modules appear as JARs (`build/tasks/_lib2_jarJvm/lib2-jvm.jar`), transitive `lib3` included; no directories |

The module's own JAR is also on the runtime classpath; `runtimeDependencies()` keeps excluding it. No deviation from step 2.
Unlike the Jib Gradle plugin (`filter(File::exists)` silently drops missing files), this is stricter on purpose.

**Decision (2026-10-02, Simon):** keep failing; don't downgrade to a warning to match Gradle. A missing classpath
entry means the image would fail at runtime with missing classes, so stopping the build is the saner default. The
Toolchain was checked and never lists legitimately nonexistent entries (step 1), so this can't break a valid build.

Verification:

| Case | Result |
|---|---|
| harness with `/nope/missing.jar` injected | `IllegalArgumentException: The runtime classpath of the module references files that do not exist:` / `  - /nope/missing.jar` / `The image would fail at runtime…`; raised in `containerBuilder()`, before any image pull |
| harness without it | `[java, -cp, @/app/jib-classpath-file, dup.MainKt]` |
| `app2` (two local modules) | builds, `[java, -cp, @/app/jib-classpath-file, app2.MainKt]` |
| auth-demo | `[java, -cp, @/app/jib-classpath-file, college.ServerKt]`, unchanged |
