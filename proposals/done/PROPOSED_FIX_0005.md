# PROPOSED_FIX_0005: Make registry credentials portable and validated

**Status:** implemented (both plugins' `settings.kt`, `JibBuild.kt`, `Jib.kt`, `Docker.kt`, `auth-demo/module.yaml`, `auth-demo/README.md`)
**Priority:** P1 (publishing fails on CI and Linux; partial credentials are silently ignored)
**Touches:** `plugins/jib-plugin/src/JibBuild.kt`, `plugins/jib-plugin/src/Jib.kt`, `plugins/jib-plugin/src/settings.kt`, `plugins/ktor-plugin/src/settings.kt`, `plugins/ktor-plugin/src/Docker.kt`, `auth-demo/module.yaml`, `auth-demo/README.md`
**Depends on:** 0001 (README sentence), 0004 (same secret-handling principles)
**Unblocks:** 0011 (the unified configuration reuses `resolveCredentials`)

## Problems

1. **`credHelper: desktop` is machine-specific** (`auth-demo/module.yaml`). In Jib 0.28.2, a configured helper that's missing throws a `CredentialRetrievalException`. The retrieval chain does **not** catch it and fall back to the Docker config. On a Linux CI runner or a Colima/OrbStack machine, `publishImage` fails even when `docker login` has stored valid credentials. (Your teammate confirmed this against the 0.28.2 source.)
2. **It's also unnecessary.** `factory.dockerConfig()` (`JibBuild.kt:270`) already reads `credsStore`/`credHelpers` from `~/.docker/config.json`. On Docker Desktop that file contains `"credsStore": "desktop"`. The base-image pull in my scratch build logged "Using credentials from Docker config".
3. **`DOCKER_CONFIG` is ignored.** `factory.dockerConfig()` without arguments reads `~/.docker/config.json`. CI tools (`docker/login-action` with a custom config, `act`, sandboxed runners) set `DOCKER_CONFIG` to another directory. "Just run `docker login`" then doesn't work.
4. **Partial credentials are silently dropped** (`JibBuild.kt:262`): `if (username != null && password != null)`. In ktor-plugin, both fields are nullable. A username without a password silently falls through to other sources, and the eventual 401 error says nothing about the misconfiguration.
5. **The only explicit password option is plain YAML** (`ExternalRegistrySettings.password`, `AuthSettings.password`). That pushes users toward committing a token. Nobody uses the plugins yet, so this fix removes plaintext passwords entirely instead of deprecating them.

## Proposed solution

### 1. auth-demo: remove the helper

```diff
       externalRegistry:
         namespace: vergauwensimon
         project: avans-college-auth
-        credHelper: desktop
```

README (the sentence 0001 rewrote):

```markdown
Run `docker login` once; Jib reads the same credentials Docker uses (`~/.docker/config.json`, or `$DOCKER_CONFIG`). No registry secret is stored in this project.
```

### 2. Shared credential resolution with validation (`JibBuild.kt`)

Move all checks into one function that knows which image it's for, so every error names the image:

```kotlin
data class RegistryCredentials(
    val username: String? = null,
    /** Name of the host environment variable holding the password; read when the build runs. */
    val passwordFromHost: String? = null,
    val credHelper: String? = null,
    val credHelperEnvironment: Map<String, String> = emptyMap(),
)

/** A validated explicit credential source, or `null` to rely on Docker's own configuration. */
private sealed interface ExplicitCredential {
    data class Known(val credential: Credential) : ExplicitCredential
    data class Helper(val executable: String) : ExplicitCredential
}

private fun RegistryCredentials.resolve(image: ImageReference): ExplicitCredential? {
    require((username == null) == (passwordFromHost == null)) {
        "Incomplete credentials for $image: set both 'username' and 'passwordFromHost', or neither to use `docker login` credentials"
    }
    require(credHelper == null || username == null) {
        "Set either 'username'/'passwordFromHost' or 'credHelper' for $image, not both"
    }
    return when {
        username != null -> {
            val password = System.getenv(passwordFromHost!!)
                ?: error("Host environment variable '$passwordFromHost' (password for $image) is not set")
            ExplicitCredential.Known(Credential.from(username, password))
        }
        credHelper != null -> ExplicitCredential.Helper(credHelperExecutable(credHelper, image))
        else -> null
    }
}

/** Like the Jib plugins: a path or full name is used as is, a suffix such as `desktop` is expanded. Fails early if missing. */
private fun credHelperExecutable(helper: String, image: ImageReference): String {
    val name = if ('/' in helper || helper.startsWith("docker-credential-")) helper else "docker-credential-$helper"
    val found = if ('/' in name) Path.of(name).isExecutable() else onPath(name)
    require(found) {
        "Credential helper '$name' (for $image) was not found. Remove 'credHelper' to use the credentials from `docker login`, " +
            "or install the helper."
    }
    return name
}

private fun onPath(executable: String): Boolean =
    System.getenv("PATH").orEmpty().split(File.pathSeparator).any { dir ->
        Path.of(dir, executable).isExecutable() || Path.of(dir, "$executable.exe").isExecutable()
    }
```

The early check deliberately **fails** instead of skipping the helper. An explicit setting should be honoured, as it is in the Jib plugins. The difference is that the failure now happens before any network work, with a message that says how to fix it.

### 3. Respect `DOCKER_CONFIG` (`toRegistryImage`)

```kotlin
private fun JibImage.toRegistryImage(): RegistryImage {
    val imageReference = ImageReference.parse(reference)
    val registryImage = RegistryImage.named(imageReference)
    val factory = CredentialRetrieverFactory.forImage(imageReference, ::log, credentials.credHelperEnvironment)

    when (val explicit = credentials.resolve(imageReference)) {
        is ExplicitCredential.Known -> registryImage.addCredentialRetriever(factory.known(explicit.credential, "auth"))
        is ExplicitCredential.Helper -> registryImage.addCredentialRetriever(factory.dockerCredentialHelper(explicit.executable))
        null -> Unit
    }
    registryImage.addCredentialRetriever(dockerConfigFile()?.let(factory::dockerConfig) ?: factory.dockerConfig())
    registryImage.addCredentialRetriever(factory.wellKnownCredentialHelpers())
    registryImage.addCredentialRetriever(factory.googleApplicationDefaultCredentials())
    return registryImage
}

/** `$DOCKER_CONFIG/config.json` when set, as the Docker CLI does; otherwise Jib's default (`~/.docker/config.json`). */
private fun dockerConfigFile(): Path? = System.getenv("DOCKER_CONFIG")?.takeIf { it.isNotBlank() }?.let { Path.of(it, "config.json") }
```

`CredentialRetrieverFactory.dockerConfig(Path)` exists in 0.28.2 (verified with `javap`).

### 4. Settings: the password only comes from a host variable

The plaintext `password` settings are **removed**, not deprecated: nobody uses the plugins yet. The only way to give an explicit password is `passwordFromHost`, the name of an environment variable on the machine running the task (your shell locally, the runner on CI). The value never appears in `module.yaml`, the logs or the image.

This matches 0004's `docker.environment.host`:

| | `docker.environment.host` (0004) | `passwordFromHost` (this fix) |
|---|---|---|
| Shape | map: container name → host name | single host name |
| Host variable missing | **warning**, the variable is skipped: a container can start without an optional variable | **error**, before any network work: a forgotten credential can never work |

Rejected alternatives:

- **`passwordEnvironmentVariable`** (earlier draft name): doesn't say *whose* environment, and doesn't match the `host` group users know from `runDocker`.
- **Reusing `password` with a `$NAME` reference** (`password: "$GHCR_TOKEN"`): the `$` is noise when every value is a reference, and it would differ from `environment.host`, which names host variables without `$`. A field called `password` also invites pasting a real token, and the "is not set" error would then print it.
- **Checking that the value looks like a variable name** (e.g. `[A-Z_][A-Z0-9_]*`, to catch a pasted token): a heuristic that fails both ways. All-uppercase tokens pass, legal lowercase names fail. Dropped.

ktor-plugin `ExternalRegistrySettings`:

```kotlin
    /** Prefer `docker login` (no settings needed). Otherwise set [username] plus [passwordFromHost]. */
    val username: String?
    /** Name of the host environment variable holding the password or access token, e.g. `GHCR_TOKEN`. Fails if unset. */
    val passwordFromHost: String?
```

Also update the `credHelper` KDoc there: "instead of [username] and [passwordFromHost]".

jib-plugin `AuthSettings`: `password` is replaced by `passwordFromHost`, and both fields stay required inside `auth`. So `auth` with only one of them is rejected when the Toolchain reads the project, with a file and line.

```kotlin
@Configurable
interface AuthSettings {
    val username: String
    /** Name of the host environment variable holding the password or access token, e.g. `GHCR_TOKEN`. Fails if unset. */
    val passwordFromHost: String
}
```

This differs from the Jib Gradle plugin, where `auth.password` takes a literal (usually filled with `System.getenv(…)` in the build script). Mention it in the jib-plugin KDoc's list of differences from Gradle.

Example:

```yaml
# ktor-plugin
externalRegistry:
  hostname: ghcr.io
  namespace: vergauwensimon
  project: avans-college-auth
  username: vergauwensimon
  passwordFromHost: GHCR_TOKEN

# jib-plugin
to:
  image: ghcr.io/vergauwensimon/avans-college-auth
  auth:
    username: vergauwensimon
    passwordFromHost: GHCR_TOKEN
```

### Recommended CI recipe (README)

```yaml
- uses: docker/login-action@v3
  with:
    username: ${{ vars.DOCKERHUB_USERNAME }}
    password: ${{ secrets.DOCKERHUB_TOKEN }}
- run: ./kotlin do publishImage     # no credential settings in module.yaml
```

## Verification

- `credHelper: does-not-exist` → fails immediately with the "was not found … Remove 'credHelper'" message, before pulling anything.
- ktor-plugin: `username` without `passwordFromHost` (or the reverse) → "Incomplete credentials for registry-1.docker.io/…".
- `passwordFromHost: NOT_SET` → "Host environment variable 'NOT_SET' (password for …) is not set", before any network work.
- `password: x` in either plugin → "Unknown property" from the Toolchain.
- `DOCKER_CONFIG=$(mktemp -d)`, then `docker login` into that directory, then run `publishImageToLocalRegistry` (base pull) → the log shows `Using credentials from Docker config (<tmp>/config.json)`.
- Unit tests for `RegistryCredentials.resolve` (0015). They need no registry.

Results, from a scratch copy on 0.12.2 running `./kotlin do publishImage`. Each validation error appeared within about 2 seconds, before any network work:

| Config | Result |
|---|---|
| `username` only, or `passwordFromHost` only | `Incomplete credentials for vergauwensimon/avans-college-auth: set both 'username' and 'passwordFromHost', …` |
| `passwordFromHost: NOT_SET_ANYWHERE` | `Host environment variable 'NOT_SET_ANYWHERE' (password for …) is not set` |
| `credHelper: does-not-exist` | `Credential helper 'docker-credential-does-not-exist' (for …) was not found. …` |
| `username` + `passwordFromHost` + `credHelper` | `Set either 'username'/'passwordFromHost' or 'credHelper' for …, not both` |
| `password: hunter2` | Toolchain: `Unknown property 'password'` |
| jib-plugin `from.auth` with only `username` | Toolchain: `No value for required property 'passwordFromHost'`, at `module.yaml:51:9` |
| `DOCKER_CONFIG=<tmp>` (fake credentials) on `buildImage` | `Using credentials from Docker config (<tmp>/config.json) for eclipse-temurin:25-jre`, then the expected 401 |
