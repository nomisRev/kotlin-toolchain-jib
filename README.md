# Jib plugin for the Kotlin Toolchain

The Jib plugin provides first-class container image creation for Kotlin Toolchain modules using Google Jib Core. It works for any JVM application. This repository is a living example that accompanies the KLIP "Ktor on the Kotlin Toolchain". Nothing is published from it.

- `jib-plugin`: the plugin
- `app`: a sample Ktor application that uses it
- `proposals`: design notes for implemented and planned features

`libs.versions.toml` pins Jib Core 0.28.2, and the root wrapper pins Kotlin Toolchain 0.12.2.

Start at `jib-plugin/plugin.yaml` and `jib-plugin/src/JibBuild.kt`. Run the plugin tests with `./kotlin test -m jib-plugin`.
Run `sh integration-tests/output-paths.sh` to check custom outputs in a temporary project using the real wrapper and a `scratch` base.
Run `sh integration-tests/extra-directories.sh` to check explicit mappings, permissions and changes to copied files.
Run `sh integration-tests/commands.sh` to verify the three registered commands.
Run `sh integration-tests/load-image.sh` to check the Docker client handoff without a daemon.
Run `sh integration-tests/jvm-flags.sh` to verify JVM flags appear in the image and the Jib build log.
Run `sh integration-tests/multi-module.sh` to launch a two-module app from the extracted image with the host JVM and both generated argument files.

To use the plugin, copy `jib-plugin` and the `jib-core` entry of `libs.versions.toml` into a project, list the directory under both `modules` and `plugins` in `project.yaml`, and enable it in the application's `module.yaml` (see [Configuration schema](#configuration-schema)). Tasks receive the module's typed artifacts rather than guessing build output paths.

Try it with the sample application. Replace `to.image` in `app/module.yaml` before publishing:

```sh
./kotlin check
./kotlin do buildImage
# Load the image into the local Docker daemon
./kotlin do loadImage
# Start the sample and publish its HTTP port
docker run --rm -p 8080:8080 ghcr.io/my-org/my-app:1.0.0
# Publish when ready (external registry write)
./kotlin do publishImage
```

The plugin no longer provides an `imageConfig` preview. Use `buildImage` to produce a local tarball without pushing. Only `publishImage` resolves push credentials. Pulling a private base image can still require credentials.

Jib logs the container entrypoint during the build. The plugin then prints the digest and a suggested next step. For a tarball this is a `docker load` command. After `loadImage` it suggests a `run --rm` command using the configured Docker client. After a push it prints `<image>@<digest>`.

If you used `runDocker`, remove the `run` block from `module.yaml` and use `loadImage` followed by your container CLI. Supply port mappings and runtime variables there, for example `docker run --rm -p 8080:8080 -e JWT_SECRET <image>` to forward an exported variable. Keep secrets out of `container.environment` because those values are stored in the image.

Image commands still run on every invocation to account for mutable base images and external actions such as publishing.

All image tasks of a module share one Jib layer cache, `build/tasks/_<module>_jib-cache`, so switching between `buildImage`, `loadImage` and `publishImage` only rebuilds changed layers.

The explicit task form is `./kotlin task :app:buildImage@jib-plugin`. `buildImage` writes `build/tasks/_app_buildImage@jib-plugin/jib-image.tar` with this wrapper. That is this task's output, not a promised stable compiler artifact directory.

## Configuration schema

The `jib-plugin` settings configure image creation: `from`, `to`, `application`, `container`, `extraDirectories`, `dockerClient`, `outputPaths`, and `allowInsecureRegistries`.

- `from.javaVersion`: picks the default base image `eclipse-temurin:<javaVersion>-jre` and is checked against `settings.jvm.release`. Defaults to the module JDK version. With a custom `from.image`, set it to the Java version that image provides: the plugin can't read it from the image, so `from.image: eclipse-temurin:21-jre` with JDK 25 and no `javaVersion` passes the check and fails at runtime.
- `from.platforms` defaults to `linux/amd64`. For `buildImage`, specify only one platform. With multiple platforms, `loadImage` lets Jib choose the image matching the Docker engine's OS and architecture. Jib warns and uses the first image if none match. Use `publishImage` for multi-platform registry output.
- `application`: configuration for application layout, packaging mode (`exploded` or `packaged`), root directory (`/app`), main class, JVM flags, and extra classpath.
  On Java 9+, the launcher reads the raw classpath from `jib-classpath-file`. Avoid spaces, quotes, backslashes and `#` in image classpath entries because Java interprets them as argument file syntax.
  Jib’s build log and the image entrypoint include `application.jvmFlags`. Keep secrets out of JVM flags.
- `extraDirectories.paths` lists the directories to copy. Omitting it or setting it to `[]` copies no extra files. Each `from` path is relative to the module and `into` defaults to the image root.
  Jib copies the contents of linked files under the link name, even when the target is outside the source directory. Exclude links to files you don't want in the image. Linked directories appear as empty directories.
- `extraDirectories.permissions` maps absolute image paths or globs to quoted three-digit octal modes. Exact paths take priority, then the first matching glob wins. Jib defaults to `644` for files and `755` for directories. A directory mode applies only to its own entry. Globs use the host filesystem's Java syntax, as do `includes` and `excludes`. Those two filters match paths relative to the source directory.
- `outputPaths` configures `buildImage` only. Set `tar`, `digest`, `imageId`, or `imageJson` relative to the module directory. Unset paths default to the task output directory. `loadImage` and `publishImage` each write metadata in their own task output directory.
- `container`: runtime container configuration including arguments (`args`), entrypoint (`mode: generated | inherit | custom`), environment, exposed ports, volumes, labels, user, working directory, and format (`docker` or `oci`).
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

Target image reference resolution:

1. `to.image` with a tag is used as is.
2. Otherwise the tag is `settings.publishing.version`, or `latest` when the module has no version.
3. Without `to.image`, the image is named after the module, e.g. `app:1.0.0`.
4. `to.tags` adds tags. `latest` is not added on top of a version tag unless listed.
5. A digest in `to.image` is rejected: a target's digest is only known after the build.
6. Pushing (`publishImage`) requires `to.image`.

This follows the Jib Gradle plugin, with one difference: Jib tags an untagged `to.image` `latest`, and Gradle builds interpolate `project.version` into it themselves. `module.yaml` can't interpolate, so the version is applied for you.

CI migration: The plugin ignores `JIB_OVERRIDES`. If your pipeline used it, update the relevant settings in `module.yaml` before invoking the Toolchain. Check `to.image` and `to.tags` before publishing. A stale variable no longer changes the configured destination.

## Registry credentials

Jib tries these in order, for pulling `from` and pushing `to`:

1. `auth: { username, passwordFromHost }` (the token comes from the named host environment variable) or `credHelper: { helper, environment }`. Not both.
2. The Docker configuration: `$DOCKER_CONFIG/config.json` or `~/.docker/config.json`, after `docker login` or `gcloud auth configure-docker`.
3. Built-in helpers: `docker-credential-gcr` for `gcr.io`, `docker-credential-ecr-login` for AWS ECR, when installed.
4. Google Application Default Credentials, for `gcr.io` and `*.docker.pkg.dev`.

For `credHelper.helper`, use a suffix such as `desktop`, the full name `docker-credential-desktop`, or an absolute path. Jib looks up the executable when it requests credentials. A missing explicit helper fails at that point. Builds that never need it can proceed.

A registry over plain HTTP, such as `localhost:5000` from `docker run -p 5000:5000 registry:2`, needs `allowInsecureRegistries: true`.
