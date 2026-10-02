# PROPOSED_FIX_0004: Keep secrets out of `runDocker` logs and out of the image

**Status:** implemented (`plugins/ktor-plugin/src/settings.kt`, `plugins/ktor-plugin/src/Docker.kt`, `auth-demo/module.yaml`)
**Priority:** P1 (secret leak)
**Touches:** `plugins/ktor-plugin/src/settings.kt`, `plugins/ktor-plugin/src/Docker.kt`, `auth-demo/module.yaml`, `auth-demo/README.md`
**Depends on:** 0002, 0003 (they establish which variables are image defaults and which are runtime secrets)
**Unblocks:** 0005 (reuses the "read a host variable by name" vocabulary), 0012 and 0013 (they reuse `dockerRunCommand`)

## Problem

Before this fix, `Docker.kt` built the command like this:

```kotlin
docker.environmentVariables.forEach { (name, value) -> addAll(listOf("-e", "$name=$value")) }
docker.hostEnvironmentVariables.forEach { addAll(listOf("-e", it)) }
add("${docker.localImageName}:${docker.imageTag}")
println(command.joinToString(" "))
```

1. **Values are printed.** `docker run --rm -p 8080:8080/tcp -e DB_PASSWORD=hunter2 …` ends up in terminal scrollback, CI logs and the Toolchain's log files.
2. **Values appear in the process arguments.** `-e NAME=value` is visible to every local user through `ps`.
3. **A single setting does two jobs.** `environmentVariables` is baked into the image, so it's unsafe for secrets. It was also the only way to give `runDocker` a value. Users who wanted a runtime-only value had nowhere to put it, so they put it in the image.
4. **Duplication.** Values already in the image's `ENV` were passed again with `-e`.
5. **No renaming.** `hostEnvironmentVariables: [DB_PASSWORD]` forwards the host's `DB_PASSWORD` only. Two projects on one machine can't each have their own `DB_PASSWORD`.

## Solution

One `environment` block. Every group maps a **container variable name** to a value, and the group decides what the value means:

```yaml
plugins:
  ktor-plugin:
    docker:
      environment:
        image:                          # container name → literal, baked into the image (public)
          HOST: 0.0.0.0
        run:                            # container name → literal, runDocker container only
          LOG_LEVEL: debug
        host:                           # container name → host variable name, forwarded by runDocker
          JWT_SECRET: JWT_SECRET
          DB_PASSWORD: AVANS_DB_PASSWORD
```

| Group | In image? | Passed to `docker run`? | Logged | Missing host variable |
|---|---|---|---|---|
| `image` | yes (`ENV`) | no (already in the image) | name and value; it's public anyway | n/a |
| `run` | no | yes | name only | n/a |
| `host` | no | yes, value read from the host variable | name only | warning, variable skipped |

Rules:

- `run` and `host` override `image` for `runDocker`. That's the point of `run`: for example, a local `DB_URL` that differs from the image default.
- A name in both `run` and `host` is an error. It's checked before the image is built.
- `run` is committed with `module.yaml`, so it's for runtime-only config that isn't secret. Secrets go in `host`.
- A missing host variable is a **warning**, not an error: a container can start without an optional variable. Credentials (0005) **fail** instead, because a forgotten credential can never work.

### Settings

```kotlin
@Configurable
interface DockerSettings {
    /** Environment variables of the container, grouped by where their value comes from. */
    val environment: EnvironmentSettings
}

@Configurable
interface EnvironmentSettings {
    val image: Map<String, String> get() = emptyMap()
    val run: Map<String, String> get() = emptyMap()
    val host: Map<String, String> get() = emptyMap()
}
```

### Building the command

`docker run -e NAME` (without `=value`) reads the value from the `docker` CLI's own environment. So only names reach the command line, and values go into `ProcessBuilder.environment()`. Host variables are resolved into ordinary runtime values first, which keeps `dockerRunCommand` a pure function of one map:

```kotlin
internal data class DockerRun(val command: List<String>, val environment: Map<String, String>)

internal fun dockerRunCommand(image: String, portMappings: List<String>, runEnvironment: Map<String, String>): DockerRun
```

```kotlin
val (present, missing) = environment.host.entries.partition { System.getenv(it.value) != null }
// warn about `missing`, naming both the host and the container variable
runEnvironment = environment.run + present.associate { (container, host) -> container to System.getenv(host) }
```

Example log output:

```
Warning: not set on this machine, so not passed to the container: NOT_SET_ANYWHERE (for PROBE_MISSING)
docker run --rm -p 8080:8080/tcp -e PROBE_RUN -e JWT_SECRET -e PROBE_RENAMED ktor-docker-image:1.0.1
```

## Designs considered and rejected

Checked against the Kotlin Toolchain 0.13.0 plugin API with a scratch plugin:

| Design | Why not |
|---|---|
| Three sibling keys (`environmentVariables`, `runEnvironmentVariables`, `hostEnvironmentVariables`) | The names don't say how the keys differ. |
| One map keyed by name, each entry `{ value, scope }` / `{ from: host, name }` | Four entry shapes for one setting. |
| `host: [JWT_SECRET, { DB_PASSWORD: AVANS_DB_PASSWORD }]` (string or map per element) | Can't be expressed. User-defined `sealed` `@Configurable` interfaces are rejected ("reserved for future use"). `@Shorthand` is `internal` in the API, so a plugin using it doesn't compile. `List<Map<…>>` and `List<Object>` both reject a bare scalar (`Expected mapping {string : string}, but got scalar`). Revisit if a later Toolchain release opens up `@Shorthand` or sealed interfaces. |
| `host` as a list of objects (`- name: JWT_SECRET`) | Works, but every entry needs `name:`, and duplicates become plugin validation instead of a Toolchain error. |
| `${HOST_VAR}` interpolation inside `run` | Values become strings the plugin parses and escapes, and nothing stops `${…}` under `image`, which would bake the secret into the image. |

The plain map has another benefit. A duplicate key inside one map is caught by the Toolchain when it reads the project, with `file:line` for both values. Checks the plugin does itself (the `run`/`host` overlap) can only be thrown from the task action: the 0.13.0 plugin API has no way to report a problem in `module.yaml` with a location.

## Compatibility

Breaking rename. `environmentVariables` becomes `environment.image`, and `hostEnvironmentVariables: [X]` becomes `environment.host: { X: X }`. `auth-demo/module.yaml` and `auth-demo/README.md` are migrated. Note this in the plugin README changelog.

## Verification

Run in a scratch copy of the repo on 0.12.2, with a fake `docker` on `PATH` that records its arguments and environment:

- The command contains `-e NAME` only. The fake `docker` received `PROBE_RUN=…`, `JWT_SECRET=…` and the renamed `PROBE_RENAMED=<value of AVANS_PROBE_HOST>` through its environment.
- `grep s3cret` over the console output and `build/logs`: no matches.
- The image `config.json` `Env` contains `HOST=0.0.0.0` and none of the `run`/`host` values.
- `JWT_SECRET` in both `run` and `host`: `JWT_SECRET set in both 'docker.environment.run' and 'docker.environment.host'; a container variable can come from only one of them`.

Unit tests are listed in 0015.
