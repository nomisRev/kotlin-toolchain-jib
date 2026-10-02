# PROPOSED_FIX_0003: Decide where the JWT signing key comes from

**Priority:** P0 if unintended; documentation-only if intentional
**Touches:** `auth-demo/resources/application.yaml`, `auth-demo/README.md`, `auth-demo/module.yaml`
**Depends on:** 0001, 0002 (same README; `runDocker` must work before you can test this)
**Unblocks:** 0004 (shows how secrets reach `runDocker`)

**Status:** decided, **option B** (`$JWT_SECRET` with a development fallback), applied by hand in `auth-demo/resources/application.yaml`. The caveats listed under B still apply: the fallback key ships in the image, and a forgotten `JWT_SECRET` falls back silently. The optional startup warning is not implemented.

## Problem

`auth-demo/resources/application.yaml:6`:

```yaml
jwt:
  secret: "JWT_SECRET:JNswxCLClIqIc/UG0QseMQLX+fFEx4mzcbETU6aGC7c="
```

Ktor's YAML config substitutes environment variables only when the value starts with `$` (`"$NAME"` or `"$NAME:default"`). Without the `$`, the secret is the literal string `JWT_SECRET:JNswx…`. As a result:

- every environment (local, `runDocker`, Render) signs tokens with **the key committed to the repository**
- forwarding `JWT_SECRET` from `module.yaml` (then `hostEnvironmentVariables: [JWT_SECRET]`) has no effect
- Render's `JWT_SECRET` (`sync: false`) has no effect
- the key ships inside the image (`/app/resources/application.yaml`), so anyone who can pull the image can forge tokens

The README says the opposite: "No signing key is committed and startup fails if it is absent" and "The signing key is injected at runtime and is not baked into the image."

## Options

### A. Require the environment variable (recommended for anything deployed)

```yaml
jwt:
  secret: "$JWT_SECRET"
```

With no default, Ktor's YAML config fails at startup when `JWT_SECRET` is missing. `Tokens.kt:17` already rejects keys shorter than 32 bytes. Together these make the README's claims true.

Local development then needs the export the README already documents:

```sh
export JWT_SECRET="$(openssl rand -base64 32)"
./kotlin run
```

### B. Environment variable with a development fallback

```yaml
jwt:
  secret: "$JWT_SECRET:JNswxCLClIqIc/UG0QseMQLX+fFEx4mzcbETU6aGC7c="
```

Zero-setup local runs, and real deployments override it. But the fallback key still ships in the image. A forgotten `JWT_SECRET` on Render silently falls back to a public key. If you choose B, make the README say so explicitly, and consider logging a warning at startup when the fallback is in use:

```kotlin
// e.g. in Tokens / config loading
if (settings.secret == DEV_FALLBACK_SECRET) log.warn("Using the development JWT key from application.yaml; set JWT_SECRET in production")
```

### C. Keep the literal (intentional for the lecture)

Then fix the documentation, not the config:

- README: replace the "No signing key is committed…" and "injected at runtime" sentences with "For the demo, the signing key is fixed in `application.yaml`."
- `module.yaml`: remove `JWT_SECRET` from `docker.environment.host`. It suggests forwarding works.
- `render.yaml`: remove the `JWT_SECRET` env var, or comment that it's unused.

## Recommended combination

Use **A**, and make the live-coding moment the switch from C to A. "This literal is a bug; one `$` fixes it" is a good teaching beat. The `module.yaml` forwarding is already in place:

```yaml
docker:
  environment:
    host:
      JWT_SECRET: JWT_SECRET   # forwarded by name to `docker run`, never baked into the image
```

## Verification (option A)

```sh
unset JWT_SECRET
./kotlin run                      # expect a startup failure mentioning JWT_SECRET

export JWT_SECRET="$(openssl rand -base64 32)"
./kotlin do runDocker &
curl -fsS localhost:8080/health

# The image must not contain a usable key
docker run --rm --entrypoint cat avans-college-auth:1.0.1 /app/resources/application.yaml | grep secret
# → secret: "$JWT_SECRET"
```
