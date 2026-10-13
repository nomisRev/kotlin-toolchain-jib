# PROPOSED_FIX_0015: Preserve regression coverage through Jib API consolidation

**Status:** existing offline coverage and CI implemented; new-feature coverage planned
**Priority:** P2
**Touches:** plugin test sources and `.github/workflows/deploy.yml`
**Depends on:** acceptance contracts in [0023](PROPOSED_FIX_0023.md) and 0017–0022

## Verified current state

The repository contains 67 annotated test cases: 51 in `jib-plugin` and 16 in `ktor-plugin`. This is a source inventory, not a fresh test-run result. CI already compiles the modules and runs `./kotlin test -m jib-plugin -m ktor-plugin`. Earlier statements that there were no tests or no CI test step are obsolete.

Plugin modules support `test/` sources directly; a separate library module is not required just to test the engine. Existing fixtures build onto `scratch`, inspect `ContainerBuildPlan` entries and read real tar archives without pulling a base image.

| Suite | Existing coverage |
|---|---|
| `CredentialsTest` | Credential pairing, helper selection, host token lookup and Docker config |
| `DefaultsTest` | Image naming/tag defaults, target validation, provenance and shared cache location |
| `EntrypointTest` | Main-class selection, custom launchers, Java argument files, dependency order/collisions and missing dependencies |
| `ExtraDirectoriesTest` | Empty directories, permissions, filters, symlinks and missing inputs |
| `JibSettingsTest` | Settings mapping, defaults, resources and packaged mode |
| `TarImageTest` | Actual tar placement, metadata and reproducibility |
| `ReportTest` | Configuration/result summaries and environment-value redaction |
| Ktor `DockerTest` | Runtime command/environment handling, default ports, Java compatibility and image settings mapping |

## Consolidation work

Move reusable Docker/runtime tests into Jib with their implementation. Replace duplicated settings-mapping tests with tests of the single resolver. Delete old alias expectations and assert the canonical command registrations from 0023. Keep behavioral regression cases rather than mechanically reproducing the former two-facade structure.

When `ktor-plugin` is removed, update the existing CI test step to `./kotlin test -m jib-plugin`. Do not add a redundant test job or require unrelated auth-demo test repairs to complete the plugin work. Run `./kotlin check` and focused plugin tests for implementation changes.

## Required coverage by issue

| Issue | Acceptance evidence |
|---|---|
| [0023](PROPOSED_FIX_0023.md) | Single command/settings owner, consumer migration, generated/custom/inherited entrypoints, CMD inheritance/clear/replace, preserved classpath ordering |
| [0022](PROPOSED_FIX_0022.md) | Actual environment delivery, structured replacement/clearing, strict types, provenance/redaction and repeated builds with overrides added/changed/removed |
| [0020](PROPOSED_FIX_0020.md) | Platform normalization and early target failures; single-platform tar metadata; opt-in registry manifest/index verification |
| [0021](PROPOSED_FIX_0021.md) | Deterministic rule precedence and real tar UID/GID/mode/time checks, including directories and extension entries |
| [0017](PROPOSED_FIX_0017.md) | WAR input binding, four layout/mode combinations, safe extraction, inherited launcher and opt-in servlet HTTP smoke test |
| [0018](PROPOSED_FIX_0018.md) | Explicit extension loading/order, tracked-input invalidation, transformed-plan validation and matching inspection/build results |
| [0019](PROPOSED_FIX_0019.md) | Versioned plan JSON, final mappings, rebuild dependencies and real Skaffold resource-sync fixture |
| [0010](PROPOSED_FIX_0010.md) | Dependency classification fallback, snapshot detection and local-module layer changes |

Keep default regression tests offline. Base-image inheritance needs a controlled base-image fixture, not `scratch` alone. Docker/Skaffold and registry tests must be clearly separated, with explicit prerequisites and disposable resources. Do not publish to an external production registry as part of routine tests.

A feature is complete only when its observable behavior is covered. Parsing a new setting or unit-testing a helper alone does not establish Toolchain input tracking, extension classloading, inherited image configuration or Skaffold interoperability.
