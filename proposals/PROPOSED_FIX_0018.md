# PROPOSED_FIX_0018: Add explicit build plan extensions to the shared pipeline

**Status:** planned; revised after API review; not implemented
**Priority:** P3
**Touches:** Jib plain build model, settings, task input bindings, final-plan validation and reporting
**Depends on:** [0023](PROPOSED_FIX_0023.md), [0021](PROPOSED_FIX_0021.md)
**Unblocks:** [0019](PROPOSED_FIX_0019.md) inspection of transformed plans

## Contract

Retain one `pluginExtensions` list. Each entry has an `implementation` class name, `properties` map (default empty), and declared `inputs` paths (default empty). List order is execution order. Reject duplicate implementation registrations initially. Load only explicitly listed classes from the plugin classpath; do not also execute ServiceLoader discoveries or load application runtime classes as extensions.

Use the existing `io.ktor.toolchain.jib` package family. The plain SPI receives the current `ContainerBuildPlan` and a context containing module root, extension properties, declared input paths and a task-owned workspace. It returns the transformed plan. Pass no registry credentials. Establish a supported way to add an extension dependency to the plugin classpath with a real integration fixture before advertising the SPI.

Run the chain after application/extra-file assembly and before final file-metadata policy, validation, inspection or containerization. Later extensions see earlier changes. Configured file rules have final precedence over extension-supplied metadata; extension metadata remains the baseline where no rule matches.

Report extension identities and order, without printing property values. Failure names the extension and stops the operation. All commands, including `imageConfig`, use the transformed plan. Validate platform restrictions, conflicting destination entries, and generated launcher/classpath references after transformation. Extensions moving JVM files must update corresponding launcher artifacts or fail validation.

## Scope

This is an advanced escape hatch for transformations not expressible through the settings. Do not create extension-based alternatives to ordinary labels, ownership or timestamps. Test with layer regrouping to demonstrate distinct functionality.

A post-assembly transformer does not supply native executable artifacts or remove the requirement to assemble a valid initial application plan. Native-image application support and framework-specific layered-JAR extraction are separate future work, not outcomes promised by this SPI issue.

Extensions must be deterministic and work offline during inspection. Their implementation classpath, properties and declared inputs must affect task invalidation. If the Toolchain cannot track them completely, disable execution avoidance for extension-enabled tasks. The module root provides context, not permission to read untracked arbitrary inputs; document this contract and test the declared-input mechanism.

## Acceptance checks

- Two extensions execute once each in configured order and can regroup layers without losing files or invalidating launch paths.
- Unlisted implementations never execute; missing classes, wrong interfaces and duplicate registrations fail clearly.
- Inspection mappings and a real tar reflect the same transformed plan and final file rules.
- Changing an extension input/property/classpath invalidates the task, or the task demonstrably always executes.
- Invalid transformed platforms, destinations and launcher paths fail before Docker/registry activity.
