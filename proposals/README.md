# Kotlin Toolchain Jib review and implementation plan

Reviewed at `c60f50f` with Kotlin Toolchain 0.12.2 and Jib Core 0.28.2. The numbered proposals record design intent. The findings below distinguish shipped behavior from proposed changes. Review issue numbers and proposal numbers are separate.

## Where the plugin adds value

Let Jib build, cache, serialize and transport images. The plugin connects Toolchain artifacts and settings to those APIs. Keep a custom behavior when a concrete Toolchain or application requirement would otherwise be lost. Prefer a regression test that demonstrates the difference.

| Feature | Recommendation and evidence |
|---|---|
| Tasks and outputs | Keep the five [commands](../jib-plugin/plugin.yaml). Use Jib's tar, daemon and registry destinations. Keep custom paths exclusive to `buildImage` because the Toolchain requires a single producer. Keep the shared application cache directory and let Jib manage the cache. |
| Module defaults | Keep deriving names, versions, the JDK default, release compatibility and manifest main class. Keep the explicit publish target requirement. Replace the [local tag regex](../jib-plugin/src/Defaults.kt) with `ImageReference.isValidTag` for module-derived tags. Preserve the hint about `settings.publishing.version`. |
| JVM layout | Keep `JavaContainerBuilder` for layers and placement. Core's generated classpath uses wildcards. The [plugin launcher](../jib-plugin/src/JibBuild.kt) preserves resolved dependency order, renamed files, extra classpath entries and argument files for custom launchers. Keep that behavior and its Java launcher tests. Reconsider the single-value `application.layout` setting before adding another layout. |
| References, tags and inspection | Jib parses destination references and checks additional tags when building. [Inspection](../jib-plugin/src/Report.kt) previews the plan and the Docker command. It still requires compiled artifacts, creates argument files and parses the base image. It cannot certify destination validity, credentials or registry reachability. |
| Credentials | `RegistryImage` starts with an empty retriever list. Keep registration through `CredentialRetrieverFactory`, including the explicit Docker config path when `DOCKER_CONFIG` is set. Keep cross-registry safeguards for plugin-provided overrides. Reassess the manual PATH search and early helper check against Jib's actual helper failure behavior before removing either. |
| Logging and metadata | Forward Jib lifecycle messages. Keep actionable output paths and digests. JVM flags are visible. Keep secrets out of the image and avoid printing run environment values. Prefer documenting named ownership once over duplicating Jib's number parsing for every configured rule, including unmatched rules. |
| Platform selection | Jib rejects multi-platform tar output. Its Docker path can select the engine's platform or fall back to the first image. The plugin currently rejects both cases. Decide whether strict Docker rejection is deliberate. Consolidate the duplicate checks in [actions](../jib-plugin/src/Jib.kt) and [containerization](../jib-plugin/src/JibBuild.kt). A message such as `nextStep` should never select an operation for validation. |
| Ports and Docker execution | Keep the range parser because YAML accepts ranges and Jib's `Port.parseProtocol` silently treats unknown protocols as TCP. Keep Docker port mappings separate. The plugin owns the `docker run` process, variable conflicts and forwarding. Leave Docker option grammar to Docker. |
| Extra directories | Keep path filtering, link containment and explicit directory handling. The [incremental index](../jib-plugin/src/JibDirectory.kt) solves overlapping inputs, but it hashes the conventional directory even when disabled or replaced. Measure that cost. All image actions still execute every time. The incremental wrapper test changes only a temporary plugin copy. |
| File rules | [Rules and parent propagation](../jib-plugin/src/JibBuild.kt) preserve first-match-per-field precedence and prevent later implicit headers resetting directory metadata. Keep the tar tests. The custom [glob implementation](../jib-plugin/src/FilePatternMatcher.kt) exists for Unix semantics across hosts. Keep its dialect bounded and test it on Linux and Windows before extending it. |
| CI overrides | Keep explicit field selection, replacement semantics and protection of credential destinations. Replace the [handwritten JSON parser](../jib-plugin/src/Overrides.kt) with a strict library. Jib already brings Jackson at runtime. Declare a direct dependency if using its APIs and update the standalone setup instructions. |

## Recommended follow-up order

Each item is an independent change. Start with a failing test or an upstream behavior probe, then review the implementation and commit it with the tests.

1. **Correct the CMD contract.** [Settings](../jib-plugin/src/settings.kt) and [0023](PROPOSED_FIX_0023.md) promise unconditional inheritance when `args` is unset. A disposable offline test used Jib's tar base API with an entrypoint and `Cmd: ["base-arg"]`, then applied the plugin's planned entrypoints. Only `inherit` preserved that CMD. Generated and custom entrypoints omitted it. [EntrypointTest](../jib-plugin/test/EntrypointTest.kt) currently checks the pre-merge plan. Add a final-image test for unset, empty and explicit arguments and document Jib's behavior.
2. **Isolate environment access (review issue 13).** Running the suite with `JIB_OVERRIDES='{"to":{"image":"review/demo:ci"}}'` yielded 116 passes and six failures. Both `toBuild` overloads read the environment by default. Move the read to the task boundary and pass overrides explicitly. Run tests with and without overrides, and exercise adding and removing them through the wrapper.
3. **Delegate JSON syntax (review issue 12).** In a temporary test, `{"from":{"javaVersion":025}}` became 25, and repeated `to.image` keys silently kept the last value. Reject invalid syntax and explicitly decide duplicate-key policy. Preserve unknown-field, type and null checks. Avoid including raw input in exceptions. Consider using the same library for metadata output.
4. **Clarify platform policy ([0020](PROPOSED_FIX_0020.md)).** Verify the local selection path against a disposable Docker environment before changing user-visible behavior. Test registry manifest media types separately with explicit opt-in. Avoid claims that every multi-platform configuration can be pushed.
5. **Cover same-size JAR collisions.** Two different 302-byte JARs named `common.jar` both mapped to `/app/libs/common-302.jar` in a temporary test. Keep duplicate detection. Report the two inputs and upstream limitation. Investigate Jib's placement upstream before introducing a second naming system. Existing collision tests use different sizes.
6. **Test Docker forwarding (review issue 15).** Use a recording executable to check the actual client environment and arguments. Host-derived values travel through the Docker CLI environment. Check the effect of `HOME` and proxy settings before deciding on a transport change. Avoid expanding a denylist based on speculation.
7. **Measure before optimizing inspection (review issue 14).** Main-class discovery and actual placement depend on built artifacts. Prefer one faithful plan. Measure cold and warm runs before introducing a second inspection path.
8. **Reduce incidental work.** Evaluate skipping metadata transformations when there are no custom rules while retaining duplicate detection, timestamp semantics and explicit parent metadata. Consolidate duplicated test fixtures. Remove stale references to the former Ktor facade and use a single source of truth for operation names.

## Proposal status

| Proposal | Current position |
|---|---|
| [0023 API consolidation](PROPOSED_FIX_0023.md) | Five commands shipped. Correct the CMD contract above. |
| [0022 CI overrides](PROPOSED_FIX_0022.md) | Shipped. Parser and test isolation remain open. |
| [0020 Platforms](PROPOSED_FIX_0020.md) | Local restrictions shipped. Docker policy and live registry coverage remain open. |
| [0021 File metadata](PROPOSED_FIX_0021.md) | Shipped with offline archive tests. Cross-host execution remains open. |
| [0010 Dependency classification](PROPOSED_FIX_0010.md) | Open. The Toolchain exposes declared dependencies and resolved files separately. The `parent.parent.parent` heuristic affects cache grouping. Measure a multi-module fixture before adding heuristics. |
| [0015 Regression coverage](PROPOSED_FIX_0015.md) | Ongoing. Its original Ktor module and CI inventory predates this standalone repository. There is no tracked GitHub Actions workflow here. |
| [0017 Servlet layouts](PROPOSED_FIX_0017.md) | Defer until there is a WAR consumer and a reliable artifact input. |
| [0018 Extensions](PROPOSED_FIX_0018.md) | Defer until a concrete transformation needs an extension API beyond Jib's build plan. |
| [0019 Inspection and Skaffold](PROPOSED_FIX_0019.md) | Defer a public JSON schema and adapter until a real consumer can verify the mappings. |

## Verification scope

On macOS, 122 plugin tests passed in the normal environment. All four [wrapper tests](../integration-tests/) passed. The override, equal-size JAR and base CMD probes used disposable projects. They are evidence for follow-up tests, outside the committed suite. The review also inspected the pinned Core classes `JavaContainerBuilder`, `RegistryImage`, `CredentialRetrieverFactory`, `StepsRunner` and `BuildImageStep`. No live Docker daemon, registry push, Windows or Linux run was used.
