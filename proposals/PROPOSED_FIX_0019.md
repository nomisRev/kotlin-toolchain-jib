# PROPOSED_FIX_0019: Extend image inspection with final file mappings and a Skaffold adapter

**Status:** planned; revised after API review; not implemented
**Priority:** P3
**Touches:** Jib inspection/reporting, plan serialization, task inputs/outputs and integration fixtures
**Depends on:** [0023](PROPOSED_FIX_0023.md), [0018](PROPOSED_FIX_0018.md), [0022](PROPOSED_FIX_0022.md)

## One inspection API

Extend `imageConfig`; do not add a second public `jibSkaffoldFiles` command or an independent file-layout calculator. Add `outputPaths.plan`, defaulting to `jib-plan.json` in the inspection task output directory. Keep human-readable console output and write machine-readable data to this declared file, avoiding contamination by Toolchain logs. Existing `imageJson` remains the result of a completed build.

Define a versioned plugin-owned plan schema containing resolved image reference, platforms, entrypoint mode/command, layer identities, exact source-to-destination mappings, and input provenance (direct/generated/rebuild-only). Include resolved file metadata. Do not serialize credentials, environment values or arbitrary extension properties. This schema is not advertised as a Skaffold schema.

Use final layers after extensions and file rules. Handle renamed colliding JARs, application roots, extra-file filters, destination collisions, servlet layouts and packaged applications. Source dependencies used to decide when to rebuild are distinct from image-file mappings: include module/project configuration, version catalog, plugin and extension inputs, and relevant source roots via verified Toolchain APIs or explicit bindings. Do not guess compiler output paths.

## Skaffold integration boundary

The local upstream implementation separates dependency metadata (`build`, `inputs`, `ignore` in `SkaffoldFilesOutput`) from sync maps (`direct`, `generated` in `SkaffoldSyncMapTemplate`). The earlier combined `build`/`inputs`/`sync` example was not that protocol.

Implement a tested custom-builder adapter consuming the plugin plan and invoking canonical Jib commands. Skaffold owns sync enablement; do not introduce a second Jib `skaffold.sync` toggle. Translate the adapter's image request through 0022's single override mechanism. Document supported Skaffold version and validate generated configuration against it.

Start with direct resource sync. Custom-builder dependencies and manual sync rules must be configured explicitly; emitting JSON alone does not enable Skaffold's built-in Jib integration. Generated classes need compilation before copying, and the running JVM needs a supported reload mechanism. Treat generated or uncertain extension outputs, archives, dependency changes and deletions requiring cleanup as rebuilds until the adapter proves correct handling. Sync is not a promise of automatic class reloading.

Reference: [Skaffold custom builder documentation](https://skaffold.dev/docs/pipeline-stages/builders/custom/).

## Acceptance checks

- `imageConfig` writes valid versioned JSON and matching human output without Docker, credentials or registry access; compilation and task-workspace writes are allowed.
- Every exported destination matches the final tar plan, including extension moves, filters, WAR layout and duplicate JAR names.
- Dependency changes trigger rebuilds; direct resource changes sync to correct paths in a real Skaffold fixture.
- Packaged applications and unsupported generated/deleted-file cases rebuild rather than expose false sync mappings.
- Secrets are absent from the plan; no second public inspection command or source-to-image mapping configuration is added.
