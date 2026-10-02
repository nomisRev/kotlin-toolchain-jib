# PROPOSED_FIX_0006: Resolve the main class only for the Java entrypoint

**Status:** implemented (steps 2-3 and a clearer error in `JibBuild.kt`, KDoc in jib-plugin `settings.kt`; step 1 rejected, see below)
**Priority:** P2 (reproduced: a custom entrypoint fails without `Main-Class`)
**Touches:** `plugins/jib-plugin/src/JibBuild.kt`, `plugins/jib-plugin/src/settings.kt`
**Depends on:** nothing in code; listed after the deploy fixes by priority
**Unblocks:** 0007 (which restructures the same function)

## Problem

`JibBuild.kt:149` runs main-class discovery unconditionally:

```kotlin
val mainClass = container.mainClass ?: mainClassOf(module.jar)
```

`container.entrypoint` is consulted only later, at line 197. So:

- An explicit `entrypoint: [/app/run.sh]` with a JAR that has no `Main-Class` fails with "No main class configured or detected…". That contradicts the KDoc in `settings.kt:109`: "`jvmFlags`, `mainClass` and classpath settings are then ignored." (Your teammate reproduced this.)
- `javaBuilder.addJvmFlags(...)` and `.setMainClass(...)` (lines 177-178) are redundant either way. The plugin always overwrites the entrypoint with its own at line 196, so these calls only create a way to fail.

A second, related gap: the Toolchain already knows the configured main class (`settings.jvm.mainClass`, exposed to plugins as `${module.settings.jvm.mainClass}`, confirmed in the 0.12.2 schema). The plugin ignores it and reopens the JAR instead.

## Proposed solution

### 1. ~~Pass the configured main class in~~ (rejected)

Probed on 0.12.2: `${module.settings.jvm.mainClass}` is only the value the user wrote. With the `main.kt` convention
(no setting), it resolves to `null`, while the module JAR's manifest has `Main-Class: probe.MainKt`. The Toolchain decides the
class in `MainClassFinderKt.findEffectiveJvmMainClass` (setting, else the package of a `main.kt` in `src`), and the
JAR task writes it into the manifest. So the manifest already holds both cases and the reference adds nothing. It wouldn't
remove the JAR input either (see below). The precedence is `container.mainClass` → the manifest.

The error now names both Toolchain options: "No main class in <jar>: set 'settings.jvm.mainClass' in module.yaml, or put
the top-level `main` function in a file named main.kt in 'src' (the Kotlin Toolchain convention)".

### 2. Resolve lazily, only for the Java entrypoint

Order of precedence: `container.mainClass` → `settings.jvm.mainClass` → the JAR manifest (the auto-detected case).

```kotlin
private fun JibBuild.resolveMainClass(): String =
    container.mainClass ?: mainClassOf(module.jar)

private fun JibBuild.containerBuilder(): JibContainerBuilder {
    val appRoot = AbsoluteUnixPath.get(container.appRoot)
    val filesModificationTime = parseFilesModificationTime(container.filesModificationTime)

    val javaBuilder = JavaContainerBuilder.from(from.toRegistryImage())
        .setAppRoot(appRoot)
        .setModificationTimeProvider { _, _ -> filesModificationTime }
        // …dependencies, resources and classes exactly as today…
        // No addJvmFlags/setMainClass: the entrypoint below is always set explicitly,
        // and JavaContainerBuilder then leaves the entrypoint unset instead of failing.

    val classpath = javaClasspath(appRoot)   // unchanged list today; built from layer contents in 0007

    return javaBuilder.toContainerBuilder().apply {
        setEntrypoint(container.entrypoint ?: javaEntrypoint(resolveMainClass(), classpath))
        // …rest unchanged…
    }
}

private fun JibBuild.javaEntrypoint(mainClass: String, classpath: List<String>): List<String> =
    listOf("java") + container.jvmFlags + listOf("-cp", classpath.joinToString(":"), mainClass)
```

`JavaContainerBuilder.toContainerBuilder()` throws only when JVM flags are set without a main class ("Failed to construct entrypoint on JavaContainerBuilder; jvmFlags were set, but mainClass is null", seen in the 0.28.2 bytecode). With neither set, it simply leaves the entrypoint empty, and the next line sets it.

### 3. A warning instead of silent ignoring

> Narrowed by 0007: with the JVM argument files, only `jvmFlags` is truly ignored, so the warning now names only that.

If both `entrypoint` and Java-only settings are present, tell the user once:

```kotlin
if (container.entrypoint != null) {
    val ignored = buildList {
        if (container.mainClass != null) add("mainClass")
        if (container.jvmFlags.isNotEmpty()) add("jvmFlags")
        if (container.extraClasspath.isNotEmpty()) add("extraClasspath")
        if (container.expandClasspathDependencies) add("expandClasspathDependencies")
    }
    if (ignored.isNotEmpty()) log.warn("'container.entrypoint' is set, so ${ignored.joinToString()} ${if (ignored.size == 1) "is" else "are"} ignored")
}
```

(`log.warn` stands for the plugin's logger. Today that's `println`; 0013 introduces a small logger.)

0007 adds Jib's standard `/app/jib-classpath-file` and `/app/jib-main-class-file`. Custom entrypoints can then reuse the computed values without hard-coding them, which is the recommended Jib pattern:

```yaml
container:
  entrypoint: [sh, -c, 'exec java $JAVA_OPTS -cp @/app/jib-classpath-file @/app/jib-main-class-file']
```

## About the JAR dependency

Your teammate is right: resolving the main class from settings does **not** by itself stop the Toolchain from building the JAR. `${module.jar}` is still an `@Input`, so the task graph still depends on the jar task. Removing that dependency in exploded mode needs a separate task variant without the `jar` input, or Toolchain support for conditional inputs. That's a build-time optimisation and isn't part of this fix. It's noted in 0014.

## Verification

- A test (0015) with a JAR whose manifest has no `Main-Class` and `entrypoint: [/bin/sh, -c, "echo ok"]` builds, and `config.json` has that entrypoint.
- The same JAR without an entrypoint fails with "No main class configured or detected… set 'container.mainClass'".
- auth-demo: the entrypoint stays `[java, -cp, /app/resources:/app/classes:/app/libs/*, college.ServerKt]` (compare with the scratch build).

Results, from a scratch copy on 0.12.2:

| Case | Result |
|---|---|
| `jvm/lib` JAR (no `Main-Class`), `entrypoint: [/bin/sh, -c, "echo ok"]`, `jvmFlags` | builds; `Warning: 'container.entrypoint' is set, so 'container.jvmFlags' is ignored`; entrypoint `[/bin/sh, -c, echo ok]` |
| same JAR, no entrypoint | `No main class in nomain-jvm.jar: set 'settings.jvm.mainClass' …` |
| `jvm/app` with `src/main.kt`, no setting (ktor-plugin) | `[java, -cp, /app/classes:/app/libs/*, probe.MainKt]` |
| auth-demo | `[java, -cp, /app/resources:/app/classes:/app/libs/*, college.ServerKt]`, unchanged |
