# Jib plugin for the Kotlin Toolchain

Build a container image for a Kotlin Toolchain JVM application. The plugin supplies compiled classes, resources, dependencies and module defaults to Jib Core. You can build a tarball without installing Docker.

This repository accompanies the KLIP “Ktor on the Kotlin Toolchain”. It contains the [plugin](jib-plugin/), a [sample Ktor app](app/module.yaml) and [design notes](proposals/README.md). The plugin is unpublished. The wrapper pins Kotlin Toolchain 0.15.0 and the version catalog pins Jib Core 0.28.4.

## Try the sample

Run `./kotlin do buildImage` from the repository root. The sample writes `build/tasks/_app_buildImage@jib-plugin/jib-image.tar`. To select the module explicitly, use `./kotlin task :app:buildImage@jib-plugin`.

| Command | Destination | Requirements |
| --- | --- | --- |
| `./kotlin do buildImage` | Local tarball | Access to the base image |
| `./kotlin do loadImage` | Local Docker daemon | A running daemon and a Docker client |
| `./kotlin do publishImage` | Registry | An explicit `to.image` and push access |

To start the sample locally, load the image and map the HTTP port.

```sh
./kotlin do loadImage
docker run --rm -p 8080:8080 ghcr.io/my-org/my-app:1.0.0
```

Open http://localhost:8080 to see `Hello from Ktor!`. `loadImage` uses the registry host only as part of the image name and doesn't contact that registry. The sample image is `linux/amd64`, so Docker prints a platform warning and emulates it on ARM machines.

**Before publishing**, replace `to.image` in [app/module.yaml](app/module.yaml) with a repository you control. Only `publishImage` resolves push credentials. All three commands may need credentials to pull a private base image.

To try publishing without a remote registry, start a local one.

```sh
docker run -d --name jib-registry -p 127.0.0.1:5001:5000 registry:2
```

Then change these settings under `plugins.jib-plugin` in `app/module.yaml`. The registry uses plain HTTP, so it needs `allowInsecureRegistries`.

```yaml
to:
  image: localhost:5001/my-app
allowInsecureRegistries: true
```

Publish the image and list its tags.

```sh
./kotlin do publishImage
curl http://localhost:5001/v2/my-app/tags/list
```

Jib logs the container entrypoint during the build. The plugin then prints the digest and a suggested next step. For a tarball this is a `docker load` command. After `loadImage` it suggests a `run --rm` command using the configured Docker client. After a push it prints `<image>@<digest>`.

Every invocation runs the image task. Jib reuses unchanged application layers across all three tasks in `build/tasks/_<module>_jib-cache`. Each task writes `jib-image.digest`, `jib-image.id` and `jib-image.json` in its output directory by default.

## Use the plugin in another project

1. Copy the [jib-plugin directory](jib-plugin/) into the project root and merge the `jib-core` entry from [libs.versions.toml](libs.versions.toml) into your version catalog.
2. Add `jib-plugin` to both `modules` and `plugins` in [project.yaml](project.yaml).
3. Enable the plugin in your application's `module.yaml`. For a local build, this is enough.

```yaml
plugins:
  jib-plugin:
    enabled: true
```

## Configuration schema

The [settings interfaces](jib-plugin/src/settings.kt) define the options under `plugins.jib-plugin`. The [task definitions](jib-plugin/plugin.yaml) show which settings each command uses.

### Base image and application

- The default base is `eclipse-temurin:<javaVersion>-jre`. The Java version defaults to the module JDK. For a custom `from.image`, set `from.javaVersion` to the Java version it provides. Otherwise the plugin skips the compatibility check against `settings.jvm.release` or the module JDK.
- `from.platforms` defaults to `linux/amd64`. Use one platform for a tarball. For Docker, Jib selects a match for the engine or falls back to the first image. Use `publishImage` for multi-platform registry output.
- `application.mode` defaults to `exploded`, with separate classes and resources. Use `packaged` to include the module JAR. Both modes place the application under `application.root` (default `/app`) and prepend `application.extraClasspath` entries to the classpath.
- `application.mainClass` overrides the main class from the module JAR manifest. On Java 9+, the generated launcher reads `jib-classpath-file`. Avoid spaces, quotes, backslashes and `#` in image classpath entries because Java interprets them as argument file syntax.

### Entrypoint and arguments

| `container.entrypoint.mode` | What runs | When `container.args` is omitted |
| --- | --- | --- |
| `generated` (default) | Java with `application.jvmFlags`, the classpath and the main class | No program arguments |
| `inherit` | The base image entrypoint | Keeps the base image CMD |
| `custom` | The list in `container.entrypoint.command` | No program arguments |

In every mode, `args: []` clears the arguments and a nonempty list replaces them. Only `generated` accepts `application.jvmFlags`. Jib logs the entrypoint, including these flags. Keep secrets out of JVM flags and `container.environment`, which is stored in the image.

### Files and outputs

- `extraDirectories.paths` lists the directories to copy. Omitting it or setting it to `[]` copies no extra files. Each `from` path is relative to the module and `into` defaults to the image root.
  Jib copies the contents of linked files under the link name, even when the target is outside the source directory. Exclude links to files you don't want in the image. Linked directories appear as empty directories.
- `extraDirectories.permissions` maps absolute image paths or globs to quoted three-digit octal modes. Exact paths take priority, then the first matching glob wins. Jib defaults to `644` for files and `755` for directories. A directory mode applies only to its own entry. Globs use the host filesystem's Java syntax, as do `includes` and `excludes`. Those two filters match paths relative to the source directory.
- `outputPaths` configures `buildImage` only. Set `tar`, `digest`, `imageId`, or `imageJson` relative to the module directory. Unset paths default to the task output directory. `loadImage` and `publishImage` each write metadata in their own task output directory.

### Container and Docker client

- `container` also accepts `environment`, `volumes`, `labels`, `user`, `workingDirectory` and `format` (`docker` or `oci`). Set `creationTime` to `EPOCH` (default), `USE_CURRENT_TIMESTAMP` or an ISO 8601 timestamp with an offset.
- `container.ports` exposes image ports from 1 through 65535. Jib accepts a single port or an inclusive ascending range, optionally followed by `/tcp` (default) or `/udp`. Use lowercase protocols and omit whitespace within each quoted entry. For example, `["8080", "5300-5302/udp"]` exposes one TCP port and three UDP ports. Use `docker run -p` to map host ports.
- `dockerClient.executable` and `dockerClient.environment` configure the client Jib uses for `loadImage`.

```yaml
plugins:
  jib-plugin:
    enabled: true
    to:
      image: docker.io/<user>/<repository>
    application:
      jvmFlags: [-XX:MaxRAMPercentage=75]
    container:
      environment: { HOST: 0.0.0.0 }
```

## Migrating older configurations

Use `buildImage` to inspect a local tarball after removing `imageConfig` from scripts. The plugin ignores `JIB_OVERRIDES`. Set the destination and tags in `module.yaml` before publishing.

If you used `runDocker`, remove the `run` block from `module.yaml` and use `loadImage` followed by your container CLI. Supply port mappings and runtime variables there, for example `docker run --rm -p 8080:8080 -e JWT_SECRET <image>` to forward an exported variable.

### Migrating from automatic `jib/` discovery

**Existing builds that rely on `jib/` will silently omit its files.** Add this mapping under `plugins.jib-plugin` in `module.yaml` to keep copying the directory contents to the image root.

```yaml
extraDirectories:
  paths:
    - from: jib
```

### Migrating from `files.rules`

Remove the `files` block. Move permissions for copied files and directories to `extraDirectories.permissions`. For example, this makes `jib/bin/start.sh` executable at `/srv/bin/start.sh` and restricts the other scripts to their owner.

```yaml
plugins:
  jib-plugin:
    enabled: true
    extraDirectories:
      paths:
        - from: jib
          into: /srv
      permissions:
        "/srv/bin/*.sh": "700"
        "/srv/bin/start.sh": "755"
```

Permissions no longer apply to application classes, dependencies or JVM argument files. Jib supplies ownership and file modification times. The plugin no longer sets per-file owners, propagates directory metadata across layers or accepts `files.modificationTime`. The image's `container.creationTime` setting is unchanged.

## Image name and tag

1. `to.image` with a tag is used as is.
2. Otherwise the tag is `settings.publishing.version`, or `latest` when the module has no version.
3. Without `to.image`, the image is named after the module, e.g. `app:1.0.0`.
4. `to.tags` adds tags. `latest` is not added on top of a version tag unless listed.
5. The plugin rejects a digest in `to.image` because the digest is known only after the build.
6. Pushing (`publishImage`) requires `to.image`.

## Registry credentials

Jib tries the following sources in order when pulling from `from` or pushing to `to`.

1. `auth: { username, passwordFromHost }` (the token comes from the named host environment variable) or `credHelper: { helper, environment }`. Choose one per image.
2. Docker credentials in `$DOCKER_CONFIG/config.json` or `~/.docker/config.json`, after `docker login` or `gcloud auth configure-docker`.
3. Installed helpers such as `docker-credential-gcr` for `gcr.io`, `docker-credential-ecr-login` for AWS ECR.
4. Google Application Default Credentials, for `gcr.io` and `*.docker.pkg.dev`.

For `credHelper.helper`, use a suffix such as `desktop`, the full name `docker-credential-desktop`, or an absolute path. Jib looks up the executable when it requests credentials. A missing explicit helper fails at that point. Builds that never need it can proceed.

A registry over plain HTTP, such as the [local registry example](#try-the-sample), needs `allowInsecureRegistries: true`. The example uses port 5001 because AirPlay Receiver often occupies port 5000 on macOS.

## Testing

Run `./kotlin test -m jib-plugin` for the plugin tests. The [wrapper tests](integration-tests/) each create a temporary project and use a `scratch` base. They require no Docker daemon or registry push.

```sh
sh integration-tests/commands.sh          # Registered commands
sh integration-tests/multi-module.sh      # Compare clean builds and launch with both argument files
sh integration-tests/jvm-flags.sh         # Image configuration and Jib logging
sh integration-tests/extra-directories.sh # Mappings, permissions and changed files
sh integration-tests/output-paths.sh      # Custom tarball and metadata paths
sh integration-tests/load-image.sh        # Docker client handoff with a stub
```
