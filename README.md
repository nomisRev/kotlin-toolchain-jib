# Jib plugin for the Kotlin Toolchain

The Jib plugin provides first-class container image creation for Kotlin Toolchain modules using Google Jib Core. It works for any JVM application. This repository is a living example that accompanies the KLIP "Ktor on the Kotlin Toolchain". Nothing is published from it.

- `jib-plugin`: the plugin
- `app`: a sample Ktor application that uses it
- `proposals`: design notes for implemented and planned features

`libs.versions.toml` pins Jib Core 0.28.2, and the root wrapper pins Kotlin Toolchain 0.12.2.

Start at `jib-plugin/plugin.yaml` and `jib-plugin/src/JibBuild.kt`. Run the plugin tests with `./kotlin test -m jib-plugin`.
Run `sh integration-tests/output-paths.sh` to check custom outputs in a temporary project using the real wrapper and a `scratch` base.
Run `sh integration-tests/extra-directories.sh` to check automatic discovery, explicit mappings and disabling extra files.
Run `sh integration-tests/image-config.sh` to check offline inspection and run environment conflicts.
Run `sh integration-tests/jvm-flags.sh` to verify JVM flags appear in the image, the build log, and the inspection output.

To use the plugin, copy `jib-plugin` and the `jib-core` entry of `libs.versions.toml` into a project, list the directory under both `modules` and `plugins` in `project.yaml`, and enable it in the application's `module.yaml` (see [Configuration schema](#configuration-schema)). Tasks receive the module's typed artifacts rather than guessing build output paths.

Try it with the sample application. Replace `to.image` in `app/module.yaml` before publishing:

```sh
./kotlin check
# Preview the resolved configuration without contacting Docker or a registry
./kotlin do imageConfig
./kotlin do buildImage
# Load the image into the local Docker daemon
./kotlin do loadImage
./kotlin do runDocker
# Publish when ready (external registry write)
./kotlin do publishImage
```

`imageConfig` previews the image plan and checks the environment names used by `runDocker`. It can display a private image without reading registry tokens or running credential helpers. Jib checks the destination reference and additional tags when you build. Only `publishImage` resolves push credentials.

Every build prints what it builds (image and where its name and tag came from, base image, platform, entrypoint) and, afterwards, the digest, where the image went and what to do next: a pasteable `docker load` command for a tarball, `./kotlin do runDocker` after `loadImage`, and `<image>@<digest>` after a push. Environment variables and credentials appear by name only. `runDocker` names the container after the module (`docker ps` shows `app`).

The Toolchain tracks the conventional `jib/` directory in an incremental `indexJibDirectory` task. This keeps it separate from explicitly configured inputs, including `from: jib`. The index records paths and file hashes even when an explicit mapping replaces the default. Image commands still run on every invocation to pick up `JIB_OVERRIDES`, mutable base images and external actions such as publishing.

All image tasks of a module share one Jib layer cache, `build/tasks/_<module>_jib-cache`, so switching between `buildImage`, `loadImage` and `publishImage` only rebuilds changed layers.

The explicit task form is `./kotlin task :app:buildImage@jib-plugin`. `buildImage` writes `build/tasks/_app_buildImage@jib-plugin/jib-image.tar` with this wrapper. That is this task's output, not a promised stable compiler artifact directory.

## Configuration schema

The `jib-plugin` settings configure image creation: `from`, `to`, `application`, `container`, `extraDirectories`, `files`, `dockerClient`, `outputPaths`, `allowInsecureRegistries`, and `run`.

- `from.javaVersion`: picks the default base image `eclipse-temurin:<javaVersion>-jre` and is checked against `settings.jvm.release`. Defaults to the module JDK version. With a custom `from.image`, set it to the Java version that image provides: the plugin can't read it from the image, so `from.image: eclipse-temurin:21-jre` with JDK 25 and no `javaVersion` passes the check and fails at runtime.
- `application`: configuration for application layout, packaging mode (`exploded` or `packaged`), root directory (`/app`), main class, JVM flags, and extra classpath.
  On Java 9+, the launcher reads the raw classpath from `jib-classpath-file`. Avoid spaces, quotes, backslashes and `#` in image classpath entries because Java interprets them as argument file syntax.
  Build logs, `imageConfig`, and the image entrypoint all include `application.jvmFlags`. Keep secrets out of JVM flags.
- `extraDirectories.paths` defaults to copying the contents of the module's `jib/` directory to the image root when it exists. An explicit list replaces that default. Use `[{ from: jib, into: /srv }]` to change its destination or `[]` to disable copying.
  A selected file symlink copies its target under the link name. The final target must be inside the same source directory, even through a chain of links. Exclude external links or copy the intended files into the source directory. Directory symlinks produce empty directories with a warning.
- `files.rules[].pattern` matches the entire container path, preserving case and Unicode spelling on every host. Use `/` as the separator. Within one component, `*` matches zero or more characters, `?` matches one, and `[a-z]` or `[!0-9]` matches one character in or outside a range. Use `{bin,lib}` for alternatives without nesting. Only `**` spans separators, so `/app/**` matches descendants and excludes `/app` itself. The `includes` and `excludes` under `extraDirectories.paths` use the host filesystem's glob syntax.
- For `files.rules[].ownership`, use numeric IDs such as `"1001:1002"` to set the UID and GID. An omitted group defaults to GID 0. Jib stores names in tar headers without looking them up in the base image. For example, `"demo:staff"` writes numeric IDs `0:0` and `"1001:staff"` writes `1001:0`. Changing `container.user` only changes the process identity.
- `outputPaths` configures `buildImage` only. Set `tar`, `digest`, `imageId`, or `imageJson` relative to the module directory. Unset paths default to the task output directory. `loadImage`, `publishImage`, and `runDocker` each write metadata in their own task output directory.
- `container`: runtime container configuration including arguments (`args`), entrypoint (`mode: generated | inherit | custom`), environment, exposed ports, volumes, labels, user, working directory, and format (`docker` or `oci`).
- `container.ports` exposes image ports from 1 through 65535. Use a single port or an inclusive ascending range, optionally followed by `/tcp` (default) or `/udp`. For example, `["8080", "5300-5302/udp"]` exposes one TCP port and three UDP ports. Use `run.ports` for host mappings.
- `run`: only for the container `runDocker` starts. `ports` (`docker run -p` strings, default `8080:8080`, `[]` for none), `environment`, and `environmentFromHost` (container variable name to host variable name, for secrets). `run.environment` and `run.environmentFromHost` names may not start with `DOCKER_`: their values reach the container through the `docker` CLI's environment.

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
    run:
      environmentFromHost: { JWT_SECRET: JWT_SECRET }
```

## Image name and tag

Target image reference resolution:

1. `to.image` with a tag is used as is.
2. Otherwise the tag is `settings.publishing.version`, or `latest` when the module has no version.
3. Without `to.image`, the image is named after the module, e.g. `app:1.0.0`.
4. `to.tags` adds tags. `latest` is not added on top of a version tag unless listed.
5. A digest in `to.image` is rejected: a target's digest is only known after the build.
6. Pushing (`publishImage`) requires `to.image`.

This follows the Jib Gradle plugin, with one difference: Jib tags an untagged `to.image` `latest`, and Gradle builds interpolate `project.version` into it themselves. `module.yaml` can't interpolate, so the version is applied for you.

## Registry credentials

When `from` or `to` sets `auth` or `credHelper`, a `JIB_OVERRIDES` image change on that side must keep the same registry host and port. Repository and tag changes are allowed. An omitted image defaults to Docker Hub. To switch registries in CI, omit explicit credentials on that side and configure Docker credentials for each registry.

Jib tries these in order, for pulling `from` and pushing `to`:

1. `auth: { username, passwordFromHost }` (the token comes from the named host environment variable) or `credHelper: { helper, environment }`. Not both.
2. The Docker configuration: `$DOCKER_CONFIG/config.json` or `~/.docker/config.json`, after `docker login` or `gcloud auth configure-docker`.
3. Built-in helpers: `docker-credential-gcr` for `gcr.io`, `docker-credential-ecr-login` for AWS ECR, when installed.
4. Google Application Default Credentials, for `gcr.io` and `*.docker.pkg.dev`.

A registry over plain HTTP, such as `localhost:5000` from `docker run -p 5000:5000 registry:2`, needs `allowInsecureRegistries: true`.
