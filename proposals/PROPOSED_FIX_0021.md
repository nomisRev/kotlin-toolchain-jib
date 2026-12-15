# PROPOSED_FIX_0021: Unify image file permissions ownership and timestamps

**Status:** implemented
**Priority:** P2 (shared file-policy API)
**Touches:** Jib settings, final layer metadata processing, reporting and tar tests
**Depends on:** [0023](PROPOSED_FIX_0023.md)

## Replace parallel metadata controls

Introduce one root `files` block for image file metadata. Move `container.filesModificationTime` to `files.modificationTime`, retaining the `EPOCH_PLUS_SECOND` default and ISO-8601 parsing. Replace `extraDirectories.permissions` with `files.rules`. Do not add an ownership map or per-source timestamp setting beside these controls. No compatibility aliases are retained.

```yaml
files:
  modificationTime: EPOCH_PLUS_SECOND
  rules:
    - pattern: /app/config/private.key
      permissions: "600"
      ownership: "1001:1001"
    - pattern: /app/config/**
      permissions: "640"
      ownership: "1001:1001"
      modificationTime: "2026-01-01T00:00:00Z"
```

Rules apply to explicitly planned files and directories across application, extra-file and extension layers. Copying sources and filtering paths remain in `extraDirectories.paths`. `container.user` controls process identity and is independent of file ownership; do not infer one from the other.

## Matching and precedence

Use normalized absolute container paths with Unix separators and one documented glob dialect, independent of the host filesystem. A literal pattern is simply a pattern without wildcards. List order is precedence: for each metadata field, the first matching rule that supplies that field wins. Exact paths have no hidden priority. Place specific rules before broad rules.

Unspecified fields retain the planned entry's baseline (plugin-generated entries use file mode 644/directory mode 755, default ownership and `files.modificationTime`). Extension-supplied metadata is the baseline for transformed entries. Apply explicit rules after all extensions; rules cannot be silently undone by an extension.

Directory rules affect the directory entry itself, not recursively its descendants. A subtree pattern must explicitly cover descendants; tests must define whether the subtree root matches. Implicit parent directories materialized only by the tar writer are not addressable by these rules: explicitly plan a directory when its metadata matters. When a later layer adds descendants of an explicitly planned directory, repeat its resolved metadata in that layer so Jib cannot reset it with an implicit parent header. Rules never create missing files or directories. Reject conflicting duplicate extraction paths before applying policy.

Validate nonempty patterns, octal permissions, ownership syntax and timestamps with the setting/rule index in the error. Pass ownership through the actual `FileEntriesLayer.Builder.addEntry` ownership argument; do not assume an `Ownership.parse` API exists. Jib Core 0.28.2 stores names in the tar user and group name fields. Each named component leaves its corresponding numeric ID at zero. An omitted group also defaults to GID zero. Warn once per configured rule with a named component in inspection and build summaries, showing the numeric IDs.

## Acceptance checks

- First-match-per-field behavior, exact/glob ordering, fallback, directory roots and descendants are deterministic on supported hosts.
- Rules cover ordinary application files, extra files and extension-produced files without separate mapping engines.
- Real tar headers verify numeric UID/GID, file/directory modes and modification times; retain symlink/empty-directory coverage.
- Invalid rules fail before image operations; reproducibility tests compare repeated builds.
- Migrate existing permission/time examples and tests; old settings are absent from the schema.
