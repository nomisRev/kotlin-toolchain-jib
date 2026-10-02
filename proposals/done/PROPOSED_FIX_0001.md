# PROPOSED_FIX_0001: Align the deployment references

**Status:** implemented (commit `7fd4094`: `render.yaml` pulls `1.0.1`, README says Java 25, dead links removed)
**Priority:** P0 (deploys the wrong image today)
**Touches:** `auth-demo/render.yaml`, `auth-demo/README.md`, `plugins/README.md`
**Depends on:** nothing
**Unblocks:** 0002, 0003 (they edit the same README sections)

> `auth-demo` is a live-coding space. Apply these edits by hand. Do not run formatters or auto-fixers over the module.

## Problem

The repository describes three different images. Publishing never updates the one Render actually runs.

| Source | What it says |
|---|---|
| `auth-demo/module.yaml:38` | `imageTag: 1.0.1` → `publishImage` pushes `avans-college-auth:1.0.1` and `:latest` |
| `auth-demo/render.yaml:9` | pulls `docker.io/vergauwensimon/avans-college-auth:demo-1` |
| `auth-demo/README.md:35` | "destination is `…:demo-1`", "Java 21" |
| `auth-demo/README.md:3` | "pins … Java **21**" |
| `auth-demo/module.yaml:29-31` | `jdk: 25`, `release: 25`, `jreVersion: 25` |

There are also two dead links to `examples/deployment/README.md`, which commit `2b18be2` deleted:

- `plugins/README.md`, last paragraph
- `auth-demo/README.md:39`

**Result:** `./kotlin do publishImage` succeeds, but Render keeps serving the stale `demo-1` image. A student following the README publishes and then sees no change.

## Proposed solution

Pick a single version string and use it everywhere. Bump it in every place together until 0012 makes the module the only source.

### 1. `render.yaml`: pull the version that gets published

```yaml
    image:
      url: docker.io/vergauwensimon/avans-college-auth:1.0.1
```

Why not `:latest`? Render caches by reference. A pinned tag makes each deploy an explicit, reviewable change, and a rollback is a one-line edit. 0012 also stops pushing `latest` implicitly, so `latest` would stop moving anyway.

### 2. `auth-demo/README.md`: correct the facts

```diff
-The project pins Kotlin Toolchain **0.12.2**, Kotlin **2.4.10**, and Java **21**.
+The project pins Kotlin Toolchain **0.12.2**, Kotlin **2.4.10**, and Java **25**.
```

```diff
-The configured destination is `docker.io/vergauwensimon/avans-college-auth:demo-1` (also tagged `latest`). Jib uses `credHelper: desktop` to read Docker Desktop's stored Docker Hub login. No registry secret is written to this project. The image targets `linux/amd64` with Java 21 and binds to `0.0.0.0`.
+The configured destination is `docker.io/vergauwensimon/avans-college-auth:1.0.1` (also tagged `latest`). Bump `docker.imageTag` in `module.yaml` and `image.url` in `render.yaml` together. The image targets `linux/amd64` with Java 25.
```

The sentence about `credHelper` is rewritten again in 0005. The claim "binds to `0.0.0.0`" is false today and is fixed by 0002, which is why it's dropped here instead of corrected.

### 3. Dead links

`plugins/README.md`: replace the last sentence.

```diff
-See [deployment](../examples/deployment/README.md) for Desktop credentials and Render runtime configuration.
+See [auth-demo: Docker Hub and Render](../auth-demo/README.md#docker-hub-and-render) for credentials and Render runtime configuration.
```

`auth-demo/README.md:39`: drop the sentence `See the [deployment walkthrough](../examples/deployment/README.md) for the webhook demo.` The webhook demo was removed along with that folder.

## Verification

```sh
# No references to removed paths or stale tags remain
grep -rn -e "examples/deployment" -e "demo-1" -e "Java 21" -e "Java \*\*21" \
  --exclude-dir=node_modules --exclude-dir=build .

# The tag in render.yaml matches the module
grep -n "imageTag" auth-demo/module.yaml
grep -n "url: docker.io" auth-demo/render.yaml
```

After the next `./kotlin do publishImage`, trigger a manual deploy on Render and confirm the image digest in the Render event log matches `build/tasks/_auth-demo_publishImage@ktor-plugin/jib-image.digest`.

## Out of scope

- A single source for the version: see 0012, which resolves the tag from module metadata.
- The `JWT_SECRET` statements in the same README: see 0003.
