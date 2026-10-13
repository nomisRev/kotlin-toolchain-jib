# Jib plugin implementation plan

Consolidate image functionality in Jib before adding the six proposed features. [0023](PROPOSED_FIX_0023.md) defines the canonical commands, settings and resolution pipeline. It governs the revised proposals below. These are planned changes, not implemented features; breaking changes are intentional and require no compatibility aliases.

| Order | Issue | Deliverable |
|---|---|---|
| 1 | [0023 — API consolidation](PROPOSED_FIX_0023.md) | One Jib owner, five commands, shared application and entrypoint model; migrate consumers and remove Ktor image facade |
| 2 | [0022 — CI overrides](PROPOSED_FIX_0022.md) | One structured `JIB_OVERRIDES` transport, replacement semantics and correct task invalidation |
| 3 | [0020 — Platforms](PROPOSED_FIX_0020.md) | Validate existing platform settings against output capabilities; defer unsupported variants |
| 4 | [0021 — File metadata](PROPOSED_FIX_0021.md) | One ordered rule model for permissions, ownership and modification times |
| 5 | [0017 — Servlet applications](PROPOSED_FIX_0017.md) | Explicit WAR input, exploded/packaged layouts and base entrypoint inheritance |
| 6 | [0018 — Extensions](PROPOSED_FIX_0018.md) | Explicit ordered transformations with declared inputs and final-plan validation |
| 7 | [0019 — Inspection and Skaffold](PROPOSED_FIX_0019.md) | Machine-readable final plan and a verified custom-builder adapter |

[0010 — dependency classification](PROPOSED_FIX_0010.md) remains open and can accompany plan extraction. [0015 — regression coverage](PROPOSED_FIX_0015.md) applies throughout. Individual proposals specify acceptance checks; no item is complete merely because its settings parse.

Keep completed issues in `done/` as historical records. Their old command names and configuration shapes are not compatibility requirements. Update active source, consumers, documentation and CI together when implementing 0023.
