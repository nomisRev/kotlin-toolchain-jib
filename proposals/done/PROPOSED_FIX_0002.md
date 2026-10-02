# PROPOSED_FIX_0002: Bind the container to all interfaces

**Status:** implemented (`auth-demo/module.yaml` and `auth-demo/README.md` by hand; the KDoc landed with 0004)
**Priority:** P0 (`runDocker` starts a container you can't reach)
**Touches:** `auth-demo/module.yaml`, `auth-demo/README.md`, `plugins/ktor-plugin/src/settings.kt` (KDoc only)
**Depends on:** 0001 (same README paragraph)
**Unblocks:** 0004 (which splits image and runtime environment)

> `auth-demo` is a live-coding space. Apply by hand.

## Problem

`auth-demo/resources/application.yaml:3`:

```yaml
server:
  port: "$PORT:8080"
  host: "$HOST:localhost"
```

Inside a container, `localhost` is the container's own loopback interface. `runDocker` publishes `-p 8080:8080/tcp`, but Docker forwards that to the container's network interface, where nothing is listening. The result is `curl: (52) Empty reply from server` or a connection reset.

Render works only because `render.yaml` explicitly sets `HOST=0.0.0.0`. Nothing does the same for `runDocker`, `publishImageToLocalRegistry` followed by `docker run`, or any other host.

## Options considered

| Option | Effect | Verdict |
|---|---|---|
| **A. Bake `HOST=0.0.0.0` into the image** with `docker.environment.image` | Every runtime gets the right default. Render's own `HOST` still overrides it. Local `./kotlin run` is unchanged. | **Recommended** |
| B. Change the `application.yaml` default to `0.0.0.0` | Local development then listens on every interface, including on public Wi-Fi. It's also an edit inside the live-coding sources. | Rejected |
| C. Make `runDocker` inject `HOST=0.0.0.0` | Assumes every Ktor app reads an environment variable called `HOST`. Many use `ktor.deployment.host` or hard-code `embeddedServer(host = …)`. Fixes only `runDocker`, not other runtimes. | Rejected |

## Proposed solution

### 1. `auth-demo/module.yaml`

```yaml
plugins:
  ktor-plugin:
    enabled: true
    docker:
      # …existing keys…
      environment:
        image:
          HOST: 0.0.0.0   # listen on all interfaces inside the container; not a secret
```

`environment.image` is baked into the image. This is the correct use of that setting: a non-secret default for the image. (Before 0004 it was called `environmentVariables` and was also repeated with `-e` on `runDocker`.)

The `HOST` entry in `render.yaml` can stay. It's harmless and documents intent. Removing it is also fine.

### 2. Plugin documentation (`plugins/ktor-plugin/src/settings.kt`)

The plugin can't know the application's host setting, so it should document the requirement next to the setting users touch first:

```kotlin
@Configurable
interface EnvironmentSettings {
    /**
     * Baked into the image as `ENV` defaults, and so visible to anyone who can pull it. Never put secrets here.
     *
     * A server in a container must listen on `0.0.0.0`, not `localhost`. If your `application.yaml` reads the host
     * from an environment variable (for example `host: "$HOST:localhost"`), set it here: `HOST: 0.0.0.0`.
     */
    val image: Map<String, String>
        get() = emptyMap()
```

### 3. `auth-demo/README.md`

The README already says "For a container use `HOST=0.0.0.0`". Add that the module now sets it:

```diff
-Optional environment settings: `HOST`, `PORT`, `JWT_ISSUER`, `JWT_AUDIENCE`. For a container use `HOST=0.0.0.0` and HTTPS at the ingress.
+Optional environment settings: `HOST`, `PORT`, `JWT_ISSUER`, `JWT_AUDIENCE`. The image sets `HOST=0.0.0.0` (see `docker.environment.image` in `module.yaml`); terminate HTTPS at the ingress.
```

## Verification

```sh
./kotlin do runDocker &       # in one terminal
curl -fsS localhost:8080/health   # in another; expect HTTP 200
docker inspect "$(docker ps -q --filter ancestor=avans-college-auth:1.0.1)" \
  --format '{{range .Config.Env}}{{println .}}{{end}}' | grep HOST
```

The image name in the filter changes once 0012 lands. Use `docker ps` if unsure.

## Optional follow-up (in 0013)

`runDocker` could probe the published port a few seconds after start. If the port refuses connections while the container is still running, it can print:

> Container is running but nothing answers on localhost:8080. Is the server listening on 0.0.0.0 inside the container?

That's a heuristic, so it belongs with the UX work, not here.
