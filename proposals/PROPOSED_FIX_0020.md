# PROPOSED_FIX_0020: Validate platform capabilities through the existing platform list

**Status:** planned; revised after API review; not implemented
**Priority:** P2
**Touches:** Jib resolution, target validation, plain platform model and reports
**Depends on:** [0023](PROPOSED_FIX_0023.md)

## Direction

`from.platforms` already configures platform selection and is passed to Jib Core. Extend validation and reporting around that existing API. Do not add a second local-platform setting, silently select the host architecture or introduce another multi-platform command.

Normalize into a named plain platform type rather than `Pair<String, String>`. Preserve the existing default `linux/amd64` for an unset or empty list. Reject blank OS/architecture values; remove duplicate pairs before deciding whether the request is multi-platform.

## Target validation

- `publishImage`: permit multiple distinct platforms within the capabilities of the pinned Jib Core version and configured image format/base. Preserve the explicit push-target requirement.
- `buildImage`, `loadImage`, `runDocker`: reject multiple platforms before credential resolution, layer assembly, Docker or network activity. Explain that this plugin/Jib version requires one platform for these outputs and point to `publishImage`.
- `imageConfig`: display all resolved platforms and which output operations support the request without performing those operations.
- A single cross-architecture tar build is allowed. Building an image does not cross-compile native dependencies or guarantee host execution/emulation.
- Revalidate the final plan after extensions so a transformer cannot bypass destination restrictions.

Report `Platform: linux/amd64` or `Platforms: linux/amd64, linux/arm64 (multi-platform registry output)`. Do not promise OCI image indexes for every image-format selection; verify the actual media type produced by the pinned Core version.

## Variant support deferred

Do not add `variant` yet. The inspected `jib-build-plan` Platform type exposes only architecture and OS. Establish support in the pinned runtime dependency, including manifest selection/serialization, before introducing a variant setting. Do not accept a field that is ignored or encode `arm/v7` as a substitute architecture value.

## Acceptance checks

- Default, duplicate, single-platform and multi-platform cases are validated consistently.
- Incompatible local operations fail before credentials, network and Docker interactions.
- A real offline tar records the configured single OS/architecture.
- A disposable-registry integration test verifies both platform manifests and the actual index/list media type. Keep registry writes opt-in.
- Extension-modified platforms are revalidated; reports reflect the final plan.
