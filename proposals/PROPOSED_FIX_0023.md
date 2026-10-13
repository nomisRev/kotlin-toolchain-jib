# PROPOSED_FIX_0023: Consolidate the Jib plugin API before adding features

**Status:** implemented
**Priority:** P1 (foundation for 0017–0022)
**Touches:** both plugin modules, project registration, consuming module settings, tests and documentation
**Depends on:** existing shared build engine from completed 0011
**Unblocks:** [0017](PROPOSED_FIX_0017.md), [0018](PROPOSED_FIX_0018.md), [0019](PROPOSED_FIX_0019.md), [0020](PROPOSED_FIX_0020.md), [0021](PROPOSED_FIX_0021.md), [0022](PROPOSED_FIX_0022.md)

## Direction

Jib owns image configuration, assembly, inspection, publishing and local execution for all JVM frameworks. Remove the Ktor image facade and its duplicated settings. There are no compatibility requirements: migrate repository consumers and delete replaced APIs without aliases or deprecation periods. The shapes below are the target design, not currently supported configuration.

Keep one command per distinct operation. Separate commands are justified by different destinations and side effects; aliases for the same operation are not.

| Canonical Jib command | Behavior | Replaces |
|---|---|---|
| `buildImage` | Write a tar archive | `jibBuildTar`, Ktor `buildImage` |
| `loadImage` | Build into the configured local daemon | `jibDockerBuild`, `publishImageToLocalRegistry`, Ktor `loadImage` |
| `publishImage` | Build and push to an explicitly configured registry target | `jib`, Ktor `publishImage` |
| `runDocker` | Build into the daemon and run the container | Ktor `runDocker` |
| `imageConfig` | Inspect resolved configuration and planned image files without pulling or pushing | `jibConfig`, Ktor `imageConfig` |

Move Ktor's reusable runtime settings and Docker-client handling into Jib. Remove `ktor-plugin` if nothing remains after this move; its own settings documentation says the other Ktor features are provided by the Toolchain. Retain native Toolchain Ktor settings in consumers.

## Canonical configuration

| Area | Decision |
|---|---|
| `from`, `to` | Keep image references, credentials and additional target tags. An explicit target is required only for publishing. Preserve module-name/version defaults and reject target digests. |
| `from.javaVersion` | Move Ktor `jreVersion` here. Without `from.image`, select the generated Temurin base, defaulting to the module JDK. With a custom base, this is an optional user declaration checked against the module Java target; do not pretend to inspect the base runtime. |
| `from.platforms` | One list for all destinations; 0020 adds capability validation. No local-platform override or host-dependent implicit selection. |
| `application` | Owns `layout`, `mode`, `root`, `mainClass`, `jvmFlags`, `extraClasspath`. Move these from `container` and replace top-level `containerizingMode`. Defaults: `layout: jvm`, `mode: exploded`, root `/app` for JVM. 0017 defines servlet inputs and combinations. |
| `container.entrypoint` | Object with `mode` (`generated`, `inherit`, or `custom`) and `command` only for custom mode. Omitted mode resolves to generated for JVM, inherit for servlet. Reject an empty custom command and explicitly configured modes/settings that conflict. |
| `container.args` | Unset inherits base CMD, `[]` clears, a list replaces. Verify this contract against built images, including custom entrypoints. |
| Remaining `container` fields | Keep environment, exposed ports, volumes, labels, user, working directory, image format and image creation time. Normalize format enum values to `docker` and `oci`. |
| `files` | 0021 replaces `container.filesModificationTime` and `extraDirectories.permissions` with global modification-time default and ordered metadata rules. |
| `extraDirectories.paths` | Keep copying, destination, includes/excludes and unset-versus-empty semantics. File metadata belongs to `files`, not parallel per-source maps. |
| `dockerClient`, `run` | Separate client process settings from container runtime settings; preserve environment forwarding and collision checks. Move Ktor's default local port mapping with the command and document it. |
| `outputPaths` | Keep tar/digest/image ID/image-result JSON. Add `plan` in 0019 for pre-build inspection metadata; it is distinct from built-image result JSON. Only tasks producing an output should declare it. |
| `allowInsecureRegistries` | One setting shared by pull and push, resolved before validation. |
| `pluginExtensions` | One explicit ordered chain under 0018. No automatic execution of discovered implementations. |
| Dynamic configuration | One structured environment override under 0022 using the same setting paths. No parallel system-property API. |

Remove `expandClasspathDependencies`: enumerate dependencies in resolved order on every supported Java version, using argument files where supported. Preserve custom Java launchers that use the generated classpath/main-class files: generate those files for JVM layout, including custom entrypoints. Reject explicitly configured JVM flags with a non-generated entrypoint; main class and extra classpath can still populate those files. Servlet layout neither requires a main class nor produces JVM argument files.

Retain meaningful distinctions: image ports versus runtime port mappings; image environment versus runtime environment versus Docker-client environment; runtime user versus file ownership; image creation time versus file modification time; primary tag versus additional tags; module main class versus intentional image-specific main class.

## One resolution and planning pipeline

1. Map settings and declared Toolchain artifacts into a plain configuration model.
2. Snapshot and parse overrides once, then apply module-derived defaults and record provenance.
3. Validate resolved configuration and operation capabilities before credential lookup or network activity.
4. Assemble application and extra-file layers using declared inputs. Preserve source provenance and classpath order.
5. Apply explicitly configured extensions in order.
6. Apply final file metadata policy and validate the transformed plan, including platform restrictions, file collisions and launch-path consistency.
7. Use that same final plan for inspection, sync mapping and containerization. Resolve credentials only for actual image operations.

The plan may reference generated files in the task workspace; inspection can compile inputs and write these files, but must not contact registries or Docker. Make this distinction explicit in help. Do not reconstruct a separate plan for reports or silently rebuild after extensions have run.

Extensions and overrides must participate in execution avoidance. Disable it for affected tasks until all relevant dynamic inputs can be tracked. Keep the shared per-module Jib layer cache even when task execution avoidance is disabled.

## Implementation order

| Step | Issue | Completion gate |
|---|---|---|
| 1 | 0023 | One owner, command family, settings schema, resolution pipeline, explicit entrypoint model; all repository consumers migrated |
| 2 | [0022](PROPOSED_FIX_0022.md) | Structured overrides, replacement semantics and cache correctness |
| 3 | [0020](PROPOSED_FIX_0020.md) | Target/platform validation before side effects |
| 4 | [0021](PROPOSED_FIX_0021.md) | Unified file metadata policy with real tar verification |
| 5 | [0017](PROPOSED_FIX_0017.md) | Verified servlet artifact inputs and entrypoint inheritance |
| 6 | [0018](PROPOSED_FIX_0018.md) | Explicit extensions, tracked inputs and one final plan |
| 7 | [0019](PROPOSED_FIX_0019.md) | Plan inspection and tested Skaffold adapter consuming final mappings |

[0010](PROPOSED_FIX_0010.md) remains a layering/provenance improvement, not a prerequisite for every feature. Implement it alongside plan extraction where practical. [0015](PROPOSED_FIX_0015.md) owns regression/CI coverage throughout; do not postpone testing until the end.

## Acceptance checks

- Only Jib registers the five commands; removed aliases and Ktor image settings are absent from active source, examples and help.
- Migrate `auth-demo/module.yaml`, `project.yaml`, README commands, tests and deployment references in one change. Preserve image names/tags unless a change is explicitly intended.
- Validate generated/custom/inherited entrypoints and CMD behavior against tar configs; preserve existing classpath collision/order and custom-launcher tests.
- The same resolved configuration drives inspection, publishing validation and `runDocker`; no task reads overrides independently.
- Keep offline tar reproducibility, secret-redaction, credentials, extra-directory and runtime-environment coverage.
- Run `./kotlin check` and focused plugin tests. CI already runs both plugin suites; once Ktor is removed, update that step to `./kotlin test -m jib-plugin` without requiring unrelated auth-demo tests to pass.
- Audit all six feature schemas against this issue before implementation. Unsupported Toolchain input/override/SPI mechanisms must be proven in a small integration fixture before the corresponding API is advertised.
