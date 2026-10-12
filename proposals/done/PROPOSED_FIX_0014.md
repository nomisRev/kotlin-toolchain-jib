# PROPOSED_FIX_0014: Decide when image tasks rerun, and keep base images fresh on purpose

**Status:** closed / finalized (Automatic avoidance retained for local tarball tasks to optimize build latency; base image freshness and pinning documented in KDoc and README)
**Priority:** P3 (correctness of incremental builds; reproducibility policy)
**Touches:** `plugins/jib-plugin/src/Jib.kt`, `plugins/ktor-plugin/src/Docker.kt`, both `settings.kt` KDocs, `plugins/README.md`
**Depends on:** 0013 (the cache moves out of the task output directory, which removes one hypothesis)
**Unblocks:** 0015 (tests can then assert the chosen behaviour)

## Problem

### A. Declared versus actual behaviour

`buildImage` (`Docker.kt:21`) and `jibBuildTar` (`Jib.kt:65`) use the default `@TaskAction`, which is `ExecutionAvoidance.Automatic`. In the scratch build, a second `./kotlin do buildImage` **with nothing changed** ran the full Jib build again: base image lookup, entrypoint log, a new tar. The cause is unknown; neither review traced it.

### B. A mutable base image

The default base image `eclipse-temurin:25-jre` is a moving tag. Even if avoidance worked, it would be fingerprinting the *name*, not the content. A cached tar would then keep an old JRE after a security release. Jib itself warns: "Base image … does not use a specific image digest - build may not be reproducible."

## Step 1: find out why it reruns

Test each hypothesis in a scratch copy:

| Hypothesis | Experiment |
|---|---|
| The application cache inside `@Output outputDir` changes the output fingerprint | After 0013 moves the cache out, rerun twice. Does it skip now? |
| Non-path parameters (`DockerSettings`) aren't fingerprinted, so the Toolchain reruns conservatively | A minimal plugin task with one `@Input Path`, one `@Output Path` and a `String` setting. Does it skip on rerun? |
| `@Input` on `CompilationArtifact` / `Classpath` is always considered changed | The same minimal task with only `@Input jar: CompilationArtifact` |
| `./kotlin do <command>` always executes the command's task | Compare with `./kotlin task :auth-demo:buildImage@ktor-plugin` |

Record the answer in `plugins/README.md`. If it's Toolchain behaviour, file an issue with the minimal plugin as a reproducer.

## Step 2: pick a policy

**Recommendation: `ExecutionAvoidance.Disabled` for all image tasks, including the tar builders.**

```kotlin
/** `buildImage`: builds the image into a tarball. Always runs: the base image tag may point to new content. */
@TaskAction(executionAvoidance = ExecutionAvoidance.Disabled)
fun buildImage(/* … */)
```

Reasons:

- It matches how the Jib Gradle plugin's tasks are commonly experienced: they run every time, and Jib's own layer cache makes the rerun cheap. Only changed layers are rebuilt, and the base image check is a manifest lookup.
- It makes the declared behaviour match the observed behaviour, whatever step 1 finds.
- Freshness of the base image then comes for free.

Revisit only if step 1 shows avoidance works and builds are noticeably slow. Even then, avoidance would only be correct for digest-pinned base images (see below).

## Step 3: base-image freshness as an explicit choice

Document both modes in the KDoc and the README:

```kotlin
/**
 * A base image to use instead of `eclipse-temurin:<jreVersion>-jre`.
 *
 * - Tag only (`eclipse-temurin:25-jre`): every build picks up the latest patch release. Fresh, not reproducible.
 * - Pinned (`eclipse-temurin:25-jre@sha256:…`): byte-for-byte reproducible builds. Update the digest on purpose,
 *   e.g. with Renovate or Dependabot (both understand image digests in YAML).
 */
val image: String?   // docker.from.image (ktor-plugin) / from.image (jib-plugin)
```

Make the resolved base digest visible so users can pin what they tested. Jib already logs `Using base image with digest: sha256:…`. 0013's summary can repeat it after the build.

Optional, small: write the base digest into `jib-image.json` for CI to pick up. `JibContainer` doesn't expose it, so capture it from the Jib log event with a regex, or skip this.

## Also tracked here: building the JAR in exploded mode

From 0006: the image tasks take `${module.jar}` as an `@Input`, so the Toolchain builds the JAR even in exploded mode, where it's only needed for the manifest. After 0006 the manifest is a fallback only. Two options:

- Split the tasks so the exploded variant doesn't declare `jar`. This needs the main class from settings, or a separate lightweight manifest read.
- Ask the Toolchain team for conditional or optional inputs.

This is a build-time optimisation only. Measure first: for auth-demo the JAR step is likely under a second.

## Verification

- After the policy change: two consecutive `./kotlin do buildImage` runs both execute (expected), and the second run reports cached application layers (0013's shared cache).
- With `from.image: eclipse-temurin:25-jre@sha256:<digest>`, rebuilding on another day produces an identical `jib-image.digest`.
- README has a "Reproducibility" section explaining the two modes.

## Status after 0011 and 0012 (2026-10-04)

**Step 1 is answered: avoidance works.** Measured with the 0011 task signatures (each settings block a separate parameter):

| Change between two `./kotlin do buildImage` runs | Result |
|---|---|
| nothing | skipped (~1 s, no base-image lookup) |
| `docker.container.jvmFlags` added | rebuilt; the entrypoint has the flag |
| `settings.publishing.version` 1.0.1 → 1.0.2 | rebuilt; RepoTags `…:1.0.2` |

Non-`Path` settings are fingerprinted. The earlier rerun of unchanged builds no longer reproduces. Either the per-block parameters fixed it, or something else changed since the scratch build; the hypotheses table no longer needs testing.

**Step 2, revisited:** the only remaining reason to disable avoidance is base-image freshness. The push tasks (`publishImage`, `jib`) and `publishImageToLocalRegistry`, `runDocker`, `jibDockerBuild` already use `ExecutionAvoidance.Disabled`, so every published or loaded image re-resolves the base tag. Only the tarball tasks (`buildImage`, `jibBuildTar`) can return a tar whose base is days old.

The choice:
- Keep `Automatic` for the tarball tasks: fast local iteration, with a stale base until the code or settings change.
- Or disable it there too, for Jib Gradle parity: every run pulls the base manifest.

Recommendation: keep `Automatic`, and say in the `buildImage` KDoc that a tar can hold an older base patch. `./kotlin clean` or a change forces a rebuild.

**Step 3 is done:** the base-image freshness and pinning text is in the `from.image` KDoc of both plugins.
