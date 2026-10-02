# PROPOSED_FIX_0007: Build the expanded classpath from where Jib actually put the files

**Status:** implemented (`JibBuild.kt`, `container.entrypoint` KDoc in jib-plugin `settings.kt`); deviations below
**Priority:** P2 (reproduced: `expandClasspathDependencies` breaks with duplicate JAR names)
**Touches:** `plugins/jib-plugin/src/JibBuild.kt`
**Depends on:** 0006 (same function; uses `javaEntrypoint` and `resolveMainClass`)
**Unblocks:** 0008, 0010 (they change which files go into the dependency layers, and this keeps the classpath correct automatically)

## Problem

`JibBuild.kt:188-189` guesses each dependency's location in the image from its file name:

```kotlin
if (container.expandClasspathDependencies) {
    dependencies.forEach { add(appRoot.resolve("libs").resolve(it.name).toString()) }
}
```

When two dependencies share a file name, `JavaContainerBuilder` renames them by appending the file size. You can see this in the 0.28.2 bytecode: `name.replaceFirst("\\.jar$", "-" + Files.size(file)) + ".jar"`. Your teammate reproduced it:

```
Image files: /app/libs/common-3.jar
             /app/libs/common-4.jar
Classpath:   /app/libs/common.jar:/app/libs/common.jar
```

Both classpath entries point at a file that doesn't exist. This is common with multi-module projects (`core.jar`, `api.jar`) and some Maven classifiers.

Copying Jib's renaming rule would fix today's case and break silently when Jib changes the rule.

## Proposed solution

Ask Jib where it placed each file. `JibContainerBuilder.describeContainer()` returns the planned `FileEntriesLayer`s, and each `FileEntry` has `sourceFile` and `extractionPath`. Both are public API in 0.28.2 / jib-build-plan 0.4.0, verified with `javap`. Build the classpath from that mapping, in runtime-classpath order.

```kotlin
private fun JibBuild.containerBuilder(): JibContainerBuilder {
    val appRoot = AbsoluteUnixPath.get(container.appRoot)
    // …javaBuilder set up exactly as after 0006…

    val builder = javaBuilder.toContainerBuilder()
    val placement = builder.placementOf(dependencies)
    val classpath = javaClasspath(appRoot, placement)

    return builder.apply {
        setEntrypoint(container.entrypoint ?: javaEntrypoint(resolveMainClass(), classpath))
        addFileEntriesLayer(jvmArgFilesLayer(appRoot, classpath))
        // …ports, labels, extra directories, etc. unchanged…
    }
}

/** Where each of [sources] ends up in the image, according to the layers Jib will actually write. */
private fun JibContainerBuilder.placementOf(sources: List<Path>): Map<Path, AbsoluteUnixPath> {
    val bySource = describeContainer().fileEntriesLayers
        .flatMap { it.entries }
        .associate { it.sourceFile to it.extractionPath }
    return sources.associateWith { source ->
        bySource[source] ?: error("Bug: $source is on the runtime classpath but was not added to the image")
    }
}

private fun JibBuild.javaClasspath(appRoot: AbsoluteUnixPath, placement: Map<Path, AbsoluteUnixPath>): List<String> = buildList {
    addAll(container.extraClasspath)
    if (packaged) {
        add("${appRoot.resolve("classpath")}/*")
    } else {
        if (module.resourceDirectories.any { it.isDirectory() }) add(appRoot.resolve("resources").toString())
        add(appRoot.resolve("classes").toString())
    }
    when {
        placement.isEmpty() -> Unit
        container.expandClasspathDependencies -> placement.values.forEach { add(it.toString()) }  // keeps classpath order
        else -> add("${appRoot.resolve("libs")}/*")
    }
}
```

`associateWith` over `sources` keeps the runtime-classpath order. That matters with `expandClasspathDependencies`, where the order decides which class wins on duplicates. `libs/*` gives no order guarantee, and that's one reason people turn on expansion in the first place.

### Jib-compatible argument files

The Jib Gradle and Maven plugins write `<appRoot>/jib-classpath-file` and `<appRoot>/jib-main-class-file`. Custom entrypoints and debugging tools rely on them. With the classpath computed in one place, adding them is cheap:

```kotlin
private fun JibBuild.jvmArgFilesLayer(appRoot: AbsoluteUnixPath, classpath: List<String>): FileEntriesLayer {
    val dir = Files.createDirectories(workDir.resolve("jvm-arg-files"))
    val classpathFile = dir.resolve("jib-classpath-file").apply { writeText(classpath.joinToString(":")) }
    val builder = FileEntriesLayer.builder().setName("jvm arg files")
        .addEntry(classpathFile, appRoot.resolve("jib-classpath-file"))
    // Only when a main class is resolvable: a custom entrypoint may have none (see 0006).
    runCatching { resolveMainClass() }.getOrNull()?.let { mainClass ->
        val mainClassFile = dir.resolve("jib-main-class-file").apply { writeText(mainClass) }
        builder.addEntry(mainClassFile, appRoot.resolve("jib-main-class-file"))
    }
    return builder.build()
}
```

Use the build's fixed modification time for these entries, as the other layers do, so the image stays reproducible.

## Why not fix the names ourselves?

Two alternatives were considered:

1. **Copy Jib's `-<size>.jar` rule.** Rejected: it duplicates internal behaviour, and it also breaks if two colliding JARs have the same size.
2. **Build the dependency layers by hand with `FileEntriesLayer`**, so the plugin owns every name. That works, but it reimplements `JavaContainerBuilder`'s layer split (release, snapshot, project). It's a lot of code to get the classpath right. Keep it in reserve if 0010 needs full control over layering.

## Verification

- Unit test (0015): two different files, both named `common.jar`, with `expandClasspathDependencies = true` → every classpath entry exists as an `extractionPath` in `describeContainer()`, and the order matches the input.
- Unit test: a tar build contains `/app/jib-classpath-file`, and its content equals the `-cp` argument of the entrypoint.
- auth-demo, default settings: the entrypoint is unchanged, `[java, -cp, /app/resources:/app/classes:/app/libs/*, college.ServerKt]`.

## Implementation notes

Deviations from the proposal:

- **`describeContainer()` is deprecated** in 0.28.2. The placement is read from `toContainerBuildPlan().layers.filterIsInstance<FileEntriesLayer>()`, which holds the same layers.
- **`mainClassOrNull()`** (`container.mainClass ?: mainClassOf(jar)`, where `mainClassOf` now returns `String?`) replaces `runCatching { resolveMainClass() }`, so real errors aren't swallowed. `javaEntrypoint` requires it and raises the 0006 message; the arg-files layer skips `jib-main-class-file` when it's `null`.
- **0006's warning is narrowed to `jvmFlags`.** `mainClass`, `extraClasspath` and `expandClasspathDependencies` now fill the arg files even with a custom entrypoint, so they're no longer ignored.

Who can hit the collision: the Toolchain rejects duplicate module names ("Module name 'common' is not unique"), so sibling-module JARs never collide. A collision needs Maven artifacts with the same artifactId and version in different groups (`a:common:1.0`, `b:common:1.0` → `common-1.0.jar`). Once 0011 lands, this applies to ktor-plugin builds too.

Results, from a scratch copy on 0.12.2. The collision case used a harness module that calls `JibBuild.containerize` directly, because the Toolchain skips `file://` repositories:

| Case | Result |
|---|---|
| `a:common:1.0` + `b:common:1.0`, `expandClasspathDependencies` | `-cp /app/classes:/app/libs/common-1.0-532.jar:/app/libs/common-1.0-561.jar`; both files in the image, in declaration order |
| same, default | `-cp /app/classes:/app/libs/*` |
| `/app/jib-classpath-file` | equals the `-cp` argument; mtime 1970 (reproducible) |
| `/app/jib-main-class-file` | `dup.MainKt`; absent for a library JAR with a custom entrypoint |
| custom entrypoint + `jvmFlags` | `Warning: 'container.entrypoint' is set, so 'container.jvmFlags' is ignored` |
| auth-demo | `[java, -cp, /app/resources:/app/classes:/app/libs/*, college.ServerKt]`, unchanged, plus the arg-files layer |
