# Local Ktor and Jib plugins

Copied from `~/Developer/ktor-amper/ktor-sample/{ktor-plugin,jib-plugin}`. The source plugins are unchanged; their original project is not modified. The formatter plugin is omitted.

`ktor-plugin` ports Ktor's container tasks and depends on `jib-plugin` for Jib Core image assembly. This is not a port of every Gradle feature. `libs.versions.toml` pins Jib Core 0.28.2, and the root wrapper pins Kotlin Toolchain 0.12.2.

Read root `project.yaml` for registration, `auth-demo/module.yaml` for enablement, then `ktor-plugin/plugin.yaml`, `ktor-plugin/src/Docker.kt` and `jib-plugin/src/JibBuild.kt`. Tasks receive the module's typed artifacts rather than guessing build output paths.

From `avans-college`:

```sh
./kotlin check
# Print the resolved image configuration (no Docker or network needed)
./kotlin do imageConfig
./kotlin do buildImage
# Optional: load the image into the local Docker daemon (Ktor Gradle name: publishImageToLocalRegistry)
./kotlin do loadImage
./kotlin do runDocker
# Publish when ready (external registry write)
./kotlin do publishImage
```

Every build prints what it builds (image and where its name and tag came from, base image, platform, entrypoint) and, afterwards, the digest, where the image went and what to do next: a pasteable `docker load` command for a tarball, `./kotlin do runDocker` after `loadImage`, and `<image>@<digest>` after a push. Environment variables and credentials appear by name only. `runDocker` names the container after the module (`docker ps` shows `auth-demo`).

All image tasks of a module share one Jib layer cache, `build/tasks/_<module>_jib-cache`, so switching between `buildImage`, `loadImage` and `publishImage` only rebuilds changed layers.

The explicit task form is `./kotlin task :auth-demo:buildImage@ktor-plugin`. `buildImage` writes `build/tasks/_auth-demo_buildImage@ktor-plugin/jib-image.tar` with this wrapper. That is this task's output, not a promised stable compiler artifact directory.

The app enables Ktor's task facade. Jib's standalone commands (`jib`, `jibDockerBuild`, `jibBuildTar`, and `jibConfig` to print the configuration) require enabling `jib-plugin` on a consuming module. See [auth-demo: Docker Hub and Render](../auth-demo/README.md#docker-hub-and-render) for credentials and Render runtime configuration.

## One configuration shape

`ktor-plugin`'s `docker` block uses the same keys as the `jib-plugin` settings, which mirror the Jib Gradle `jib { }` extension: `from`, `to`, `container`, `extraDirectories`, `dockerClient`, `outputPaths`, `allowInsecureRegistries` and `containerizingMode`. It adds two keys of its own:

- `jreVersion`: picks the default base image `eclipse-temurin:<jreVersion>-jre` and is checked against `settings.jvm.release`. Defaults to the module JDK version. With a custom `from.image`, set it to the Java version that image provides: the plugin can't read it from the image, so `from.image: eclipse-temurin:21-jre` with JDK 25 and no `jreVersion` passes the check and fails at runtime.
- `run.environment` and `run.environmentFromHost` names may not start with `DOCKER_`: their values reach the container through the `docker` CLI's environment.
- `run`: only for the container `runDocker` starts. `ports` (`docker run -p` strings, default `8080:8080`, `[]` for none), `environment`, and `environmentFromHost` (container variable name to host variable name, for secrets).

A `docker` block without `jreVersion` and `run`, moved under `jib-plugin`, builds the same image. The Toolchain can't share settings types between plugins, so `ktor-plugin/src/settings.kt` holds copies of jib-plugin's interfaces; change both together.

```yaml
plugins:
  ktor-plugin:
    enabled: true
    docker:
      to:
        image: docker.io/<user>/<repository>
      container:
        environment: { HOST: 0.0.0.0 }
        jvmFlags: [-XX:MaxRAMPercentage=75]
      run:
        environmentFromHost: { JWT_SECRET: JWT_SECRET }
```

## Image name and tag

Both plugins resolve the target the same way:

1. `to.image` with a tag or digest is used as is.
2. Otherwise the tag is `settings.publishing.version`, or `latest` when the module has no version.
3. Without `to.image`, the image is named after the module, e.g. `auth-demo:1.0.1`.
4. `to.tags` adds tags. `latest` is not added on top of a version tag unless listed.
5. A digest in `to.image` is rejected: a target's digest is only known after the build.
6. Pushing (`publishImage`, `jib`) requires `to.image`.

This follows the Jib Gradle plugin, with one difference: Jib tags an untagged `to.image` `latest`, and Gradle builds interpolate `project.version` into it themselves. `module.yaml` can't interpolate, so the version is applied for you.

Differences from the Ktor Gradle plugin: the default image name is the module name instead of `ktor-docker-image`; `latest` is not updated implicitly; the Ktor tasks also pick up the module's `jib/` folder as extra files (set `extraDirectories.paths: []` to opt out).

## Registry credentials

Jib tries these in order, for pulling `from` and pushing `to`:

1. `auth: { username, passwordFromHost }` (the token comes from the named host environment variable) or `credHelper: { helper, environment }`. Not both.
2. The Docker configuration: `$DOCKER_CONFIG/config.json` or `~/.docker/config.json`, after `docker login` or `gcloud auth configure-docker`.
3. Built-in helpers: `docker-credential-gcr` for `gcr.io`, `docker-credential-ecr-login` for AWS ECR, when installed.
4. Google Application Default Credentials, for `gcr.io` and `*.docker.pkg.dev`.

A registry over plain HTTP, such as `localhost:5000` from `docker run -p 5000:5000 registry:2`, needs `allowInsecureRegistries: true`.
