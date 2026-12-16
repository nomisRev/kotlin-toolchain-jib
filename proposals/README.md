# Jib plugin design notes

The [user guide](../README.md) describes the current plugin. These proposals record design decisions and alternatives. Some describe features that have since been removed.

[Jib Core](../libs.versions.toml) builds, caches and delivers images. The [Toolchain tasks](../jib-plugin/plugin.yaml) supply module artifacts and settings. The [integration](../jib-plugin/src/JibBuild.kt) preserves runtime classpath order, uses the module manifest to find the main class and writes the image outputs.

## Open questions

- [0010 — Dependency classification](PROPOSED_FIX_0010.md). The plugin identifies project dependencies by their location under the build directory. The [multi-module test](../integration-tests/multi-module.sh) checks that the application runs. It does not check cache reuse when a sibling module changes.
- [0015 — Regression coverage](PROPOSED_FIX_0015.md). See the [current tests](../README.md#testing) for the standalone plugin. The original proposal covered a wider project.
- **JAR collisions.** The previous review found two different `common.jar` files of the same size mapped to the same image path. The [tar test](../jib-plugin/test/TarImageTest.kt) covers different sizes. Reproduce the equal-size case with the pinned Jib version before changing placement.

## Deferred features

- [0017 — Servlet layouts](PROPOSED_FIX_0017.md)
- [0018 — Extensions](PROPOSED_FIX_0018.md)
- [0019 — Inspection and Skaffold](PROPOSED_FIX_0019.md)

## Earlier designs

| Proposal | Current behavior |
| --- | --- |
| [0020 — Platforms](PROPOSED_FIX_0020.md) | Jib selects one image for Docker. Tar output requires one platform. |
| [0021 — File metadata](PROPOSED_FIX_0021.md) | Permissions apply to explicit extra directories. Jib supplies ownership and modification times. |
| [0022 — CI overrides](PROPOSED_FIX_0022.md) | The plugin ignores `JIB_OVERRIDES`. Configure the module directly. |
| [0023 — Commands](PROPOSED_FIX_0023.md) | The plugin registers `buildImage`, `loadImage` and `publishImage`. Use your container CLI to run an image. |

The completed proposals are available in Git. To list them and read one example, run these commands from the repository root.

```sh
git ls-tree --name-only 619cc1b:proposals/done
git show 619cc1b:proposals/done/PROPOSED_FIX_0007.md
```
