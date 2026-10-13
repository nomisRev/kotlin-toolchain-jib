# PROPOSED_FIX_0017: Add servlet layouts through the shared application API

**Status:** planned; revised after API review; not implemented
**Priority:** P3
**Touches:** Jib settings, artifact bindings, application planner, entrypoint resolution and tests
**Depends on:** [0023](PROPOSED_FIX_0023.md); use [0021](PROPOSED_FIX_0021.md) for file metadata

## Problem and direction

Servlet deployment needs WEB-INF layout and a base-image launcher. Adding `container.packaging` beside `containerizingMode`, or inferring packaging from `appRoot`, creates conflicting controls. Use the canonical `application` block from 0023 and remove the old controls.

## Configuration contract

| Layout | Mode | Inputs and placement |
|---|---|---|
| `jvm` | `exploded` | Existing compiled classes, resources and dependencies beneath `application.root` |
| `jvm` | `packaged` | Existing module JAR plus runtime dependencies; retain current thin-JAR semantics |
| `servlet` | `exploded` | Deployable WAR input expanded beneath `application.root`, partitioned into WEB-INF/lib, WEB-INF/classes and web resources |
| `servlet` | `packaged` | Copy the deployable WAR unchanged to explicit `application.archiveDestination`, e.g. `/usr/local/tomcat/webapps/ROOT.war` |

Add `application.archive` as a declared input for servlet layout. Obtain it from a verified Toolchain WAR-producing task where possible; otherwise require an explicit input path with documented build dependency wiring. Never reinterpret `${module.jar}` as a WAR or guess a build-output path. WAR production is outside this issue. Reject `archive` for JVM layout, `root` for packaged servlet mode, and `archiveDestination` outside packaged servlet mode.

Require `from.image` for servlet layout. Require `application.root` for exploded servlet mode and `archiveDestination` for packaged mode. Do not guess Jetty/Tomcat, Java or Jakarta Servlet versions from image names. The user selects a base compatible with the WAR. `from.javaVersion`, when provided, is a declaration checked against the module target, not discovered image metadata.

Servlet entrypoint defaults to `inherit`; a custom command is allowed. Explicit `generated` Java entrypoint and JVM-only application settings are rejected. Do not require a main class or write JVM argument files. Keep CMD inheritance/clearing/replacement independent, as defined in 0023.

Expand archives safely, reject escaping paths, and preserve WAR contents without adding runtime dependencies a second time. Do not treat all module resources as web-root resources or assume servlet-provided dependencies belong in WEB-INF/lib.

## Acceptance checks

- Verify all four layout/mode combinations; reject conflicting and incomplete settings before image operations.
- Exploded WAR paths match its contents; packaged WAR bytes are unchanged and use the configured destination.
- Verify inherited base ENTRYPOINT/CMD, custom entrypoint, explicit CMD clearing and absence of JVM argument files for servlet images.
- Check archive traversal rejection, file metadata policy and reproducible tar output.
- Add one servlet fixture with an explicitly compatible base and verify an HTTP endpoint in an opt-in Docker integration test.
- No separate Ktor/Spring containerizer or legacy packaging alias is introduced.
