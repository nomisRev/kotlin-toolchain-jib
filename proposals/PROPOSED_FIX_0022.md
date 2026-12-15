# PROPOSED_FIX_0022: Add one structured CI override mechanism

**Status:** implemented
**Priority:** P2
**Touches:** Jib configuration resolution, task execution avoidance, reporting and tests
**Depends on:** [0023](PROPOSED_FIX_0023.md)

## One transport using existing setting paths

Read a single `JIB_OVERRIDES` environment variable containing a JSON object. Reuse canonical setting paths rather than introducing per-field environment names and system-property aliases. Do not add `-Djib.*`, `JIB_TO_IMAGE`, or a second override file/CLI mechanism in this issue.

```sh
JIB_OVERRIDES='{"to":{"image":"registry.example.com/team/service:sha-123","tags":["pr-42"]},"application":{"jvmFlags":["-Xmx512m","-Dmessage=hello world"]}}' \
  ./kotlin do publishImage
```

Initially allow `to.image`, `to.tags`, `from.image`, `from.javaVersion`, `from.platforms`, `allowInsecureRegistries`, and `application.jvmFlags`. Reject unknown/unsupported paths and malformed types instead of ignoring them. Keep credentials on the existing credential-source API; never place passwords in the override transport. This is a bounded resolver for CI parameters, not an untyped override for every task input/output.

## Resolution semantics

Snapshot the variable once per task invocation. Absent means no override; present but blank, invalid JSON or a non-object value is an error. Reject null values. Nested objects merge by supported field; scalars and lists replace the configured value. `[]` clears tags/JVM flags; an empty platforms list resolves to the documented default under 0020. Never append tags implicitly.

Precedence is override field, module.yaml field, module-derived default. An overridden untagged target still receives the module-version/latest default. Putting a tag in `to.image` sets the primary tag; `to.tags` adds other tags to that resolved reference, but its override replaces the entire configured additional-tag list.

Apply overrides before push-target validation, Java compatibility checks, platform restrictions and default selection. Every operation, including inspection and `runDocker`, uses that one resolved configuration. `from.image` and `from.javaVersion` are resolved independently; the latter remains a user declaration, never an inferred fact about a newly selected base.

Check `from.image` and `to.image` independently before resolving credentials. When that side configures `auth` or `credHelper`, reject changes to the registry host or port. Compare Jib's parsed registries, including its Docker Hub aliases and defaults. Without explicit credentials, allow registry changes and let Jib discover credentials for the resolved registry.

Record field-level provenance. Display the resolved entrypoint, including JVM flags, in build summaries and `imageConfig`. Forward Jib's lifecycle messages unchanged. JVM flags are visible in logs and in the image, so keep secrets out of them. Never print the raw override JSON.

## Execution avoidance is part of correctness

Prove that the environment reaches the plugin task process through the wrapper/Toolchain. Do not assume JVM system properties are forwarded. Ensure changes to resolved override values invalidate image tasks. If this Toolchain version cannot declare dynamic environment inputs, disable execution avoidance for affected tasks unconditionally, including `buildImage`: checking only whether an override is currently present cannot detect an override removed since the previous run. Preserve Jib's layer cache.

## Acceptance checks

- Integration fixture confirms environment delivery to task actions.
- Replacement and clearing tests cover tags/flags; spaces and commas inside individual JVM flags survive JSON decoding.
- Unknown fields, nulls, wrong types, blank image references and invalid booleans fail clearly before side effects.
- An override alone satisfies the explicit publish-target requirement; inspection and all image tasks agree on resolved values and provenance.
- Change, add and remove overrides between consecutive tar builds; output and metadata never remain stale.
- The image and reported entrypoint include resolved JVM flags. Console and plan output exclude raw override JSON, credential secrets and environment variable values.
