# PROPOSED_FIX_0009: Keep directories (and their permissions) in extra directories

**Status:** implemented (`ExtraDirectory.toLayer` in `JibBuild.kt`, KDoc in jib-plugin `settings.kt`); deviations below
**Priority:** P2 (reproduced: an extra directory containing only an empty folder produces an empty layer)
**Touches:** `plugins/jib-plugin/src/JibBuild.kt` (`ExtraDirectory.toLayer`), `plugins/jib-plugin/src/settings.kt` (KDoc)
**Depends on:** nothing in code; ordered after the classpath fixes
**Unblocks:** 0011 (ktor-plugin gains extra directories, which should already be correct)

## Problem

`JibBuild.kt:222-231` only ever adds regular files:

```kotlin
Files.walk(from).use { files ->
    files.filter { it.isRegularFile() }.sorted().forEach { file -> /* addEntry(file, …) */ }
}
```

Consequences:

1. **Empty directories disappear.** `jib/app/data/` (meant as a writable data folder) isn't in the image. Your teammate reproduced this: the generated layer had zero entries.
2. **Directory permissions can't be set.** `permissions: { /app/data: "777" }` never matches, because no directory entry exists. Parent directories are created implicitly by the tar writer with default permissions (755, owned by root). A container running as a non-root `user` therefore can't write to its own data folder. This combination comes up as soon as you follow the "don't run as root" advice (0011 exposes `user` to Ktor users).
3. **Symlinks are undefined.** `isRegularFile()` follows links, so a symlinked file is copied as its target's content. `Files.walk` doesn't follow directory links, so a symlinked directory is skipped silently.

## Proposed solution

Walk every path, add directories as directory entries, apply permission rules to both, and define symlink behaviour explicitly.

```kotlin
private fun ExtraDirectory.toLayer(permissions: Map<String, String>, modificationTime: Instant): FileEntriesLayer {
    require(from.isDirectory()) { "Extra directory '$from' does not exist or is not a directory" }
    val fileSystem = FileSystems.getDefault()
    val includeMatchers = includes.map { fileSystem.getPathMatcher("glob:$it") }
    val excludeMatchers = excludes.map { fileSystem.getPathMatcher("glob:$it") }
    val permissionMatchers = permissions.map { (glob, octal) ->
        fileSystem.getPathMatcher("glob:$glob") to FilePermissions.fromOctalString(octal)
    }
    fun permissionsFor(target: AbsoluteUnixPath, default: FilePermissions) =
        permissionMatchers.lastOrNull { (matcher, _) -> matcher.matches(Path.of(target.toString())) }?.second ?: default

    val intoPath = AbsoluteUnixPath.get(into)
    val builder = FileEntriesLayer.builder().setName("extra files")
    Files.walk(from).use { paths ->
        paths.filter { it != from }.sorted().forEach { path ->
            val relative = from.relativize(path)
            if (excludeMatchers.any { it.matches(relative) }) return@forEach
            val target = intoPath.resolve(relative)
            when {
                Files.isSymbolicLink(path) && path.isDirectory() ->
                    log.warn("Skipping symlinked directory $path in extra directory $from; Jib layers cannot contain symlinks")
                path.isDirectory() -> {
                    // With includes, keep a directory only if it matches itself; parents of included files are created implicitly.
                    if (includeMatchers.isEmpty() || includeMatchers.any { it.matches(relative) }) {
                        builder.addEntry(path, target, permissionsFor(target, FilePermissions.DEFAULT_FOLDER_PERMISSIONS), modificationTime)
                    }
                }
                path.isRegularFile() -> {  // follows file symlinks: the target's content is copied
                    if (includeMatchers.isEmpty() || includeMatchers.any { it.matches(relative) }) {
                        builder.addEntry(path, target, permissionsFor(target, FilePermissions.DEFAULT_FILE_PERMISSIONS), modificationTime)
                    }
                }
            }
        }
    }
    return builder.build()
}
```

Notes:

- `FileEntriesLayer.Builder.addEntry(Path, AbsoluteUnixPath, FilePermissions, Instant)` accepts a directory as its source and writes a directory entry. `FilePermissions.DEFAULT_FOLDER_PERMISSIONS` (755) exists in jib-build-plan 0.4.0.
- Excluding a directory also skips its own entry. Files beneath it are still tested individually. Check this against upstream Jib's extra-directory filtering before shipping; the intent is to match it. To prune a whole subtree, users write `excludes: ["cache/**"]`.
- **Ownership:** Jib writes entries as `0:0`. Writable folders for a non-root user need permissions like `777`, or (later) an `ownership` setting. jib-build-plan has an `OwnershipProvider`, so `addEntry(..., ownership = "1000:1000")` could back a future `extraDirectories.ownership` map with the same glob semantics. That's out of scope here, but it's mentioned so the permissions design leaves room for it.
- **Glob matching** uses `Path.of(target.toString())` with the default file system. That's believed to match upstream Jib's `plugins-common`, but this hasn't been checked. Windows behaviour is unverified, so it isn't changed here.

### KDoc (`settings.kt`)

```kotlin
    /**
     * Octal permissions by glob of the path in the image, e.g. `/app/run.sh: 755` or `/app/data: 777`.
     * Applies to files and directories; the last matching glob wins. Defaults: files 644, directories 755.
     */
    val permissions: Map<String, String>
```

```kotlin
@Configurable
interface ExtraDirectorySettings {
    /** Directory whose contents are copied, including empty folders. File symlinks are copied as their target; directory symlinks are skipped. */
    val from: Path
```

## Verification

- Unit test (0015): an extra directory with an empty `data/` and `permissions: { "/data": "777" }` → the layer has one directory entry, `/data`, with permissions `777`.
- Unit test: `run.sh` with `permissions: { "/run.sh": "755" }` → unchanged behaviour.
- Unit test: `includes: ["*.sh"]` → only matching files; non-matching empty directories are absent.
- In an image: `docker run --rm --user 1000 --entrypoint sh <image> -c 'touch /app/data/x && echo ok'` prints `ok`.

## Implementation notes

Checked against upstream Jib before shipping (`JavaContainerBuilderHelper.extraDirectoryLayerConfiguration` and
`DirectoryWalker`, verbatim source from master):

- Upstream walks with `Files.walk` (no link following), filters **each path on its own** (no subtree pruning), sorts, and
  adds every remaining path, directories included. `includes`/`excludes` are matched against the path relative to the
  source directory. The implementation follows this, which confirms the proposal's note that excluding a directory
  doesn't skip its contents.
- **Deviation: permission precedence.** Upstream uses the exact path first, then the **first** matching glob in map order.
  The proposal (and the old code) used the **last** match. The implementation follows upstream, so a Gradle user's `permissions` map
  means the same thing here. The YAML map order is preserved by the Toolchain (verified below).
- **Deviation: directory symlinks.** Upstream adds them as an entry, which becomes an empty directory, because the layer writer
  follows the link for `isDirectory` but never copies its contents. The implementation skips them with
  `Warning: skipping symlinked directory '<rel>' in extra directory '<from>'; copy its contents instead`, as the
  proposal suggested. File symlinks are followed (the target's content is copied), as in upstream.

**Decisions (2026-10-02, Simon):**

- **Permission precedence follows Jib** (exact path, then the first matching glob). Confirmed as the right choice.
- **Directory symlinks: match Jib's behaviour, keep the warning.** A warning is only acceptable when the result is the
  same as Jib's. So the directory symlink becomes an empty directory entry, as upstream does (directory permissions, fixed
  modification time), and the warning says its contents were not copied. This replaces the "skip" deviation above.
  **Landed** with 0015's work, after confirming upstream: Jib's `DirectoryWalker` doesn't follow links, every walked
  path becomes an entry, and the tar builder writes a symlinked directory as an empty directory. The warning now reads
  "… becomes an empty directory; its contents are not copied". Covered by a plan test and the end-to-end tar test.
- Defaults (files 644, directories 755) are the same as Jib's `DEFAULT_FILE_PERMISSIONS_PROVIDER`, which keys on
  `Files.isDirectory(source)`.
- A missing `from` now fails with "Extra directory '<path>' does not exist or is not a directory" instead of a
  `NoSuchFileException`. The module's default `jib/` directory is still only used when it exists (`Jib.kt`).
- KDoc pitfall: Kotlin block comments nest, so a glob such as `dir/` + `**` inside KDoc opens a nested comment and breaks
  the schema processor. The KDoc says "a pattern ending in `**`" instead.

Results, from a scratch module on 0.12.2 (`jibBuildTar`, image layer listed with `tar tv`):

| Path in image | Config | Entry |
|---|---|---|
| `/app/data/` (empty folder) | `/app/data: "777"` (exact) | `drwxrwxrwx`, present |
| `/app/bin/run.sh` | `/app/bin/*: "750"` listed before `/app/bin/*.sh: "755"` | `-rwxr-x---` (first glob wins) |
| `/app/conf/nested/deep/app.conf` | `/app/conf/**: "600"` listed before exact `…/app.conf: "640"` | `-rw-r-----` (exact wins) |
| `/app/conf/nested/`, `…/deep/` | `/app/conf/**: "600"` | `drw-------` (globs apply to directories) |
| `/app/conf/` | none (`**` needs a child segment) | `drwxr-xr-x` default |
| `/app/cache/`, `/app/cache/tmp.bin` | `excludes: ["cache/**"]` | directory kept (empty), file excluded |
| `/app/link-dir` → `conf` | directory symlink | skipped, with the warning |
| `/app/link-file` → `bin/run.sh` | file symlink | regular file with `run.sh`'s content |
| `/opt/a.sh`, `/opt/sub/c.sh` | `includes: ["*.sh", "**/*.sh"]` | present; `b.txt` and the empty `emptydir/` absent |
| all entries | `filesModificationTime` default | `Jan 1 1970` |

- Docker (`jibDockerBuild` as `probe/extra:test`, removed afterwards): `docker run --user 1000 --entrypoint sh … -c 'touch /app/data/x'`
  succeeds; `touch /app/bin/y` fails as expected.
- `from: nope` → `Extra directory '…/extra/nope' does not exist or is not a directory`.
- auth-demo (no `jib/` directory): entrypoint unchanged, `[java, -cp, @/app/jib-classpath-file, college.ServerKt]`.
