# PROPOSED_FIX_0015: Regression tests for both command families

**Status:** partially implemented: tests for 0004–0009, 0016 (46 tests, offline, under a second). Tests for 0010–0014 and the CI wiring are still open.
**Priority:** P2 (there are no tests today; CI only compiles)
**Touches:** new test sources (layout below), possibly a new `plugins/jib-build` library module, `.github/workflows/deploy.yml`
**Depends on:** 0004–0014 (each proposal listed the tests it needs; this collects them)
**Unblocks:** safe iteration on everything above

## Current state

- `plugins/jib-plugin` and `plugins/ktor-plugin` have no test sources.
- `.github/workflows/deploy.yml` runs `./kotlin build`. That compiles the plugins but never exercises image assembly, settings resolution, or `runDocker` command construction.
- Every reproduced defect (0006–0009) was found by hand, in isolated scratch checks.

## Structure

Most logic already lives in plain Kotlin (`JibBuild` and each plugin's `toBuild`). Test it there, without the Toolchain's plugin machinery.

**Step 0: check whether a `jvm/amper-plugin` module can have `test/` sources** in Toolchain 0.12.2.

- **If it can:** add `plugins/jib-plugin/test/` and `plugins/ktor-plugin/test/`.
- **If it can't:** move the plain model into a library module that both plugins depend on, and test that module:

```
plugins/
  jib-build/            # product: jvm/lib, the plain model + engine (JibBuild.kt, ImageSpec.kt, Report.kt)
    module.yaml
    src/
    test/
  jib-plugin/           # settings + task actions only; depends on ../jib-build
  ktor-plugin/          # settings + task actions only; depends on ../jib-build
```

```yaml
# plugins/jib-build/module.yaml
product: jvm/lib
dependencies:
  - $libs.jib.core: exported
test-dependencies:
  - org.jetbrains.kotlin:kotlin-test-junit5   # or the Toolchain's default test framework
```

This split also makes the boundary from 0011 physical: settings live in the plugins, logic lives in the library.

## Tests that need no network: build onto `scratch`

Jib supports `scratch` as a base image (`ImageReference.scratch()`), so a test can build a real tarball offline and inspect it:

```kotlin
private fun buildTar(build: JibBuild): ImageTar {
    val tar = build.workDir.resolve("image.tar")
    build.copy(from = JibImage("scratch")).containerize(JibTarget.Tar(tar))
    return ImageTar.read(tar)  // small helper: reads manifest.json, config.json, and lists entries per layer
}

internal class ImageTar(val repoTags: List<String>, val config: JsonObject, val layers: List<List<TarEntry>>) {
    val entrypoint get() = config["config"]!!.jsonObject["Entrypoint"]!!.jsonArray.map { it.jsonPrimitive.content }
    fun entry(path: String) = layers.flatten().single { it.name == path.removePrefix("/") }
}
```

Check first that `toRegistryImage()` accepts `"scratch"`: `ImageReference.parse("scratch")` should return the scratch reference. If it doesn't, special-case it in the test helper.

Fixtures are created per test in a temp directory: tiny JARs (written with `java.util.jar.JarOutputStream`), class directories, and extra directories.

## Seam needed first: resolving host variables (from 0004)

`dockerRunCommand` is already pure. But resolving `docker.environment.host` (the `System.getenv` lookup, the missing-variable split and the `run`/`host` overlap check) is inline in `runDocker`, so tests can't reach it without changing the real environment. Extract it, with the environment lookup injected:

```kotlin
internal data class RunEnvironment(
    /** Container name → value, ready for [dockerRunCommand]. */
    val values: Map<String, String>,
    /** Host entries whose host variable isn't set: container name → host name. Reported as a warning. */
    val missing: Map<String, String>,
)

/** Fails if a name is in both [EnvironmentSettings.run] and [EnvironmentSettings.host]. */
internal fun resolveRunEnvironment(
    environment: EnvironmentSettings,
    getenv: (String) -> String? = System::getenv,
): RunEnvironment
```

`runDocker` then only prints the warning for `missing` and passes `values` to `dockerRunCommand`. `EnvironmentSettings` is a `@Configurable` interface, so a test can implement it with an `object`. If the settings types end up in a plugin module the tests can't depend on (see step 0), take three plain maps instead.

## Test matrix

| # | Area | Test | From |
|---|---|---|---|
| 1 | runDocker | `dockerRunCommand(image, ports, runEnvironment)`: no element of `command` contains a value from `runEnvironment`; names appear as `-e NAME`, and `environment` carries the values | 0004 |
| 2 | runDocker | `resolveRunEnvironment`: a host entry whose host variable isn't set lands in `missing` and not in `values` (a warning, not an error) | 0004 |
| 2a | runDocker | `resolveRunEnvironment`: renaming, `DB_PASSWORD: AVANS_DB_PASSWORD` → `values["DB_PASSWORD"]` is the value of `AVANS_DB_PASSWORD` | 0004 |
| 2b | runDocker | `resolveRunEnvironment`: the same name in `run` and `host` → error naming both settings; `image` keys are never in `values` | 0004 |
| 3 | credentials | `username` without `passwordFromHost`, or the reverse → "Incomplete credentials for …" | 0005 |
| 4 | credentials | `passwordFromHost` names an unset variable → "Host environment variable '…' is not set"; the variable is read when the build runs, not when settings are parsed | 0005 |
| 5 | credentials | missing `credHelper` → "was not found … Remove 'credHelper'", with no network access | 0005 |
| 6 | credentials | `DOCKER_CONFIG` set → that config file is used (test through a small seam: `dockerConfigFile(env)`) | 0005 |
| 7 | main class | custom entrypoint + JAR without `Main-Class` → builds, and the entrypoint is preserved | 0006 |
| 8 | main class | no entrypoint, no main class anywhere → clear error | 0006 |
| 9 | main class | `settings.jvm.mainClass` wins over the manifest | 0006 |
| 10 | classpath | two different `common.jar` + `expandClasspathDependencies` → every `-cp` entry exists in the tar, in classpath order | 0007 |
| 11 | classpath | `/app/jib-classpath-file` equals the `-cp` argument | 0007 |
| 12 | classpath | a missing runtime entry → build fails, and the message names the path | 0008 |
| 13 | extra dirs | an empty folder appears as a directory entry; directory permissions apply | 0009 |
| 14 | extra dirs | includes/excludes on files and folders; a directory symlink is skipped with a warning | 0009 |
| 15 | layering | `isSnapshot` cases; a local-module JAR lands in the project layer | 0010 |
| 16 | config | ktor `docker.from`/`to`/`container`/`extraDirectories` reach `JibBuild` field for field; `jreVersion` picks the default base and is checked against `jvm.release` | 0011 |
| 17 | config | `publishImage` without `docker.to.image` fails before network access | 0011 |
| 18 | config | ktor `docker.container.jvmFlags` reach the entrypoint of a `buildImage` tar | 0011 |
| 19 | defaults | `repositoryNameOf`, `targetReference`, `requirePushTarget` (`jib-plugin/test/DefaultsTest.kt`, done) | 0012 |
| 20 | defaults | both plugins: no `to.image` → `<module>:<version>` (or `:latest`); untagged `to.image` → `:<version>` (or `:latest`); an explicit tag wins; no implicit extra `latest` (done) | 0012 |
| 21 | defaults | `run.ports: []` → no `-p`; unset → `8080:8080`; `extraDirectories.paths: []` → no extra directories | 0011, 0012 |
| 22 | defaults | `jib` without `to.image` fails before network access | 0012 |
| 23 | reporting | the summary contains the image, tar path and `docker load` hint, and no environment values | 0013 |

Example, test 10:

```kotlin
@Test
fun `expanded classpath points at files that exist when jar names collide`() {
    val a = jar(tmp.resolve("a/common.jar"), entries = mapOf("a/A.class" to byteArrayOf(1, 2, 3)))
    val b = jar(tmp.resolve("b/common.jar"), entries = mapOf("b/B.class" to byteArrayOf(1, 2, 3, 4)))
    val build = jibBuild(runtimeClasspath = listOf(a, b), container = JibContainerConfig(mainClass = "Main", expandClasspathDependencies = true))

    val image = buildTar(build)

    val classpath = image.entrypoint.let { it[it.indexOf("-cp") + 1] }.split(":")
    val libs = classpath.filter { it.startsWith("/app/libs/") }
    assertEquals(2, libs.size)
    libs.forEach { image.entry(it) } // throws if the path is not in any layer
}
```

## Integration smoke test (CI, Linux runner with Docker)

One end-to-end check of the real auth-demo image, without publishing:

```yaml
# .github/workflows/deploy.yml (new job, or a separate image.yml)
  image-smoke:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v5
      - run: ./kotlin test
      - run: ./kotlin do buildImage
      - run: docker load -i "build/tasks/_auth-demo_buildImage@ktor-plugin/jib-image.tar"
      - name: Run and probe
        env:
          JWT_SECRET: ${{ secrets.CI_JWT_SECRET || 'ci-only-secret-of-at-least-32-bytes-long!!' }}
        run: |
          docker run -d --name smoke -p 8080:8080 -e JWT_SECRET docker.io/vergauwensimon/avans-college-auth:1.0.1
          for i in $(seq 1 30); do curl -fsS localhost:8080/health && exit 0; sleep 1; done
          docker logs smoke; exit 1
```

This one job would have caught 0002 (unreachable container) and 0003 (secret not read, if the app logs or validates it), and it guards 0001-style drift if you also grep `render.yaml` for the tag in `module.yaml`:

```yaml
      - name: render.yaml pulls the configured tag
        run: |
          ref=$(grep -oE 'avans-college-auth:[A-Za-z0-9_.-]+' auth-demo/module.yaml)
          grep -q "$ref" auth-demo/render.yaml
```

## Verification

- `./kotlin test` runs the suite locally in a few seconds, offline.
- Temporarily revert any one fix from 0004–0013, and at least one test fails.
- The CI smoke job passes on `main`.

## Implementation (2026-10-02)

**Step 0:** a `jvm/amper-plugin` module can have `test/` sources in 0.12.2. `kotlin-test` with JUnit 5 is available
without `test-dependencies`, and tests in the same package reach `internal` declarations. So no `jib-build` library
module was needed. `./kotlin test` runs them, `./kotlin test -m jib-plugin` runs one module.

**Offline by construction:** fixtures build onto `scratch` (`JibImage("scratch")`). `containerBuilder().toContainerBuildPlan()`
gives the entrypoint and every file entry (source, path, permissions, mtime) without network. `containerize(JibTarget.Tar)`
onto `scratch` writes a real tarball offline too, so no opt-in end-to-end test was needed. A ~40-line `ImageTar` reader
(gzip + tar headers) in the test sources avoids a dependency, because Commons Compress is only a runtime dependency of jib-core.

**Production changes for testability (no behaviour change):**
- `JibBuild.kt`: `containerBuilder`, `ExtraDirectory.toLayer`, `ExplicitCredential`, `RegistryCredentials.resolve`,
  `credHelperExecutable` and `dockerConfigFile` go from `private` to `internal`. `resolve` and `dockerConfigFile` take a
  `getenv` parameter defaulting to `System::getenv`.
- `Jib.kt`: `JibSettingsValues` and its `toBuild` go to `internal`.
- `Docker.kt`: `DockerSettings.toBuild` goes to `internal`. The host-variable logic of `runDocker` is extracted into
  `resolveRunEnvironment(run, host, getenv)` → `RunEnvironment(values, missing)`, as proposed, taking plain maps.

**Behaviour change requested by Simon (0009 follow-up):** a symlinked directory in an extra directory now becomes an empty
directory entry, as in Jib, still with a warning. It was skipped before. Verified against upstream:
`DirectoryWalker.walk()` uses `Files.walk(rootDir)` without `FOLLOW_LINKS`, `extraDirectoryLayerConfiguration` adds every
walked path, and `ReproducibleLayerBuilder` creates `new TarArchiveEntry(sourceFile, name)`, which is a directory entry
because `isDirectory()` follows the link.

**Tests:**

| File | Guards | Tests |
|---|---|---|
| `ktor-plugin/test/DockerTest.kt` | 0004 rows 1, 2, 2a, 2b; `DockerSettings.toBuild` (base image from JDK/`jreVersion`/`customBaseImage`, JRE-vs-release check, platform parsing, `environment.image` → ENV, `targetJavaVersion`) | 10 |
| `jib-plugin/test/CredentialsTest.kt` | 0005 rows 3–6 (incomplete pairs, helper + username, unset/set host variable, missing helper by name and path, `DOCKER_CONFIG`) | 9 |
| `jib-plugin/test/EntrypointTest.kt` | 0006 rows 7–8 (row 9 is obsolete: 0006 step 1 was rejected; replaced by "`container.mainClass` beats the manifest"), 0007 rows 10–11, 0008 row 12, 0016 | 13 |
| `jib-plugin/test/ExtraDirectoriesTest.kt` | 0009 rows 13–14 (empty folder, defaults 644/755, exact path then first glob, includes/excludes, directory and file symlinks, missing `from`) | 7 |
| `jib-plugin/test/JibSettingsTest.kt` | `JibSettingsValues.toBuild` (defaults, `release`, auth → `passwordFromHost`, default `jib/` extra directory, container/packaged passthrough) | 5 |
| `jib-plugin/test/TarImageTest.kt` | real tar: renamed colliding JARs exist, argfile entrypoint, extra-directory modes/empty dirs/symlink, mtime; reproducibility (two builds are byte-identical) | 2 |

**Revert spot-checks** (each fix undone in turn, tests run, fix restored):

| Reverted | Failing tests |
|---|---|
| 0004 (`-e NAME=value`) | 1 |
| 0006 (eager main class) | 2 |
| 0007 (classpath from file names) | 2 |
| 0008 (silently drop missing entries) | 1 |
| 0009 (files only in extra directories) | 5 |
| 0016 (no argument file in the entrypoint) | 3 |

**Not done yet:**
- **CI:** `.github/workflows/deploy.yml` only runs `./kotlin build`, so these tests don't run on CI. Adding
  `./kotlin test` there would currently fail on two **auth-demo** tests, unrelated to the plugins:
  `AuthenticationTest` expects the JWT claims `[sub, iss, aud, iat, exp]` but gets `role` and `username` too, and one
  case gets `429 Too Many Requests` (rate limiter) instead of `401`. A narrower option is `./kotlin test -m jib-plugin -m ktor-plugin`.
- **Docker smoke job:** not added; the workflow change needs approval.
- **Rows 15–23** (0010–0014): to be written with those fixes.
