# PROPOSED_FIX_0016: Use Jib's Java 9+ argument-file classpath

**Status:** implemented (`JibBuild.kt`, jib-plugin `Jib.kt`/`plugin.yaml`/`settings.kt`, ktor-plugin `Docker.kt`)
**Priority:** P2 (every image targets Java 21/25; the `libs/*` wildcard has no defined order)
**Touches:** `plugins/jib-plugin/src/JibBuild.kt`, `plugins/jib-plugin/src/Jib.kt`, `plugins/jib-plugin/plugin.yaml`, `plugins/jib-plugin/src/settings.kt`, `plugins/ktor-plugin/src/Docker.kt`
**Depends on:** 0007 (`/app/jib-classpath-file` and the placement-based classpath)

## Problem

The default entrypoint used `-cp /app/resources:/app/classes:/app/libs/*`. The JVM doesn't define the order of a
directory wildcard, so when two JARs contain the same class, which one loads is undefined. Since Jib 3.1, Jib
(`PluginConfigurationProcessor.computeEntrypoint`) behaves like this for Java ≥ 9:

- it always lists every dependency JAR, in classpath order, and writes the list to `/app/jib-classpath-file`;
- the entrypoint is `java <jvmFlags> -cp @/app/jib-classpath-file <mainClass>`;
- `expandClasspathDependencies` "has no effect" (Jib Gradle README). It only matters for Java 8.

## Solution

- `JibBuild.targetJavaVersion`: `settings.jvm.release`, else the JDK version. The ktor-plugin already computed it. The
  jib-plugin now also receives `moduleJavaRelease: ${module.settings.jvm.release}`.
- `javaClasspath` lists the JARs when `targetJavaVersion >= 9 || expandClasspathDependencies`, otherwise `libs/*`.
- `javaEntrypoint` uses `-cp @<appRoot>/jib-classpath-file` from Java 9, otherwise the joined classpath.
- `expandClasspathDependencies` KDoc: Java 8 only.

## User-visible change

auth-demo's entrypoint goes from `[java, -cp, /app/resources:/app/classes:/app/libs/*, college.ServerKt]` to
`[java, -cp, @/app/jib-classpath-file, college.ServerKt]`. The file lists `/app/resources`, `/app/classes` and the 88
dependency JARs in runtime-classpath order. No docs quoted the old entrypoint.

## Results

From a scratch copy on 0.12.2:

| Case | Entrypoint |
|---|---|
| auth-demo (Java 25) | `[java, -cp, @/app/jib-classpath-file, college.ServerKt]` |
| harness, Java 21, expansion off | `[java, -cp, @/app/jib-classpath-file, dup.MainKt]` |
| harness, Java 8 | `[java, -cp, /app/classes:/app/libs/*, dup.MainKt]` |
| harness, Java 8 + `expandClasspathDependencies` | `[java, -cp, /app/classes:/app/libs/common-1.0-532.jar:/app/libs/common-1.0-561.jar, dup.MainKt]` |

Docker check (Docker 29.7.2, `linux/amd64` image under Rosetta, built with `jibDockerBuild` as `probe/auth-demo:*` in the scratch copy):

| Image | Result |
|---|---|
| default entrypoint `[java, -cp, @/app/jib-classpath-file, college.ServerKt]` | `/health` 200; `POST /auth/register` 201; login returns a JWT; `/me` 200 with it, 401 without; every path in `jib-classpath-file` exists in the container |
| custom `[sh, -c, 'exec java $JAVA_OPTS -cp @/app/jib-classpath-file @/app/jib-main-class-file']` | `/health` 200; `jib-main-class-file` = `college.ServerKt`; PID 1 is `java -Xmx128m -cp @/app/jib-classpath-file @/app/jib-main-class-file` |

Earlier runtime check, before Docker was available: auth-demo's image layers were extracted, the `/app` paths in the copied
`jib-classpath-file` were pointed at the extraction, and `java -cp @file college.ServerKt` on JBR 25 started the server;
`GET /health` returned 200.
