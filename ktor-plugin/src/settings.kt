package io.ktor.toolchain

import org.jetbrains.amper.plugins.Configurable
import org.jetbrains.amper.plugins.EnumValue
import java.nio.file.Path

/**
 * Mirrors the `ktor { }` extension of the Ktor Gradle plugin.
 *
 * Only `docker` needs a plugin: the Kotlin Toolchain covers `ktor.development` (`kotlin run` with `settings.ktor`),
 * `fatJar` (`kotlin package -f executable-jar`), the BOM (`settings.ktor.applyBom`) and the OpenAPI compiler plugin
 * (`settings.kotlin.compilerPlugins`) natively.
 */
@Configurable
interface KtorSettings {
    /** The image built by the Ktor tasks. Same keys as the `jib-plugin` settings, plus [DockerSettings.jreVersion] and [DockerSettings.run]. */
    val docker: DockerSettings
}

/**
 * The same keys, nesting and defaults as the `jib-plugin` settings (the Jib Gradle `jib { }` extension), so a `docker`
 * block without `jreVersion` and `run` works unchanged under `jib-plugin`. The Toolchain can't share `@Configurable`
 * types between plugins, so the interfaces below are copies of jib-plugin's; keep them aligned by hand.
 */
@Configurable
interface DockerSettings {
    /**
     * The Java version of the image: picks the default base image `eclipse-temurin:<jreVersion>-jre`, and tells the
     * check against `settings.jvm.release` what a custom [BaseImageSettings.image] provides. Defaults to the module JDK version.
     */
    val jreVersion: Int?

    /** The base image (`jib.from`). */
    val from: BaseImageSettings

    /** The target image (`jib.to`), used by every task. `publishImage` requires [TargetImageSettings.image]. */
    val to: TargetImageSettings

    /** The container configuration (`jib.container`). */
    val container: ContainerSettings

    /** Extra files added to the image root (`jib.extraDirectories`). */
    val extraDirectories: ExtraDirectoriesSettings

    /** The Docker client used by `publishImageToLocalRegistry` and `runDocker` (`jib.dockerClient`). */
    val dockerClient: DockerClientSettings

    /** Where image metadata is written (`jib.outputPaths`). Defaults to the task output directory. */
    val outputPaths: OutputPathsSettings

    /** Allow pushing to and pulling from registries over plain HTTP (`jib.allowInsecureRegistries`), e.g. `localhost:5000`. */
    val allowInsecureRegistries: Boolean
        get() = false

    /** Whether to add the application as class/resource directories or as its JAR (`jib.containerizingMode`). */
    val containerizingMode: ContainerizingModeSetting
        get() = ContainerizingModeSetting.Exploded

    /** The container `runDocker` starts. Nothing here is stored in the image. */
    val run: RunSettings
}

@Configurable
interface RunSettings {
    /** `docker run -p` mappings such as `8081:8080` or `5000:5000/udp`. Unset: `8080:8080`. `[]`: none. */
    val ports: List<String>?

    /** Set on the `runDocker` container only, never stored in the image. Committed with `module.yaml`, so no secrets. */
    val environment: Map<String, String>
        get() = emptyMap()

    /**
     * Container variable name to host variable name, forwarded by `runDocker`, e.g. `DB_PASSWORD: AVANS_DB_PASSWORD`.
     * Use the same name on both sides to forward as is (`JWT_SECRET: JWT_SECRET`). The way to pass secrets.
     */
    val environmentFromHost: Map<String, String>
        get() = emptyMap()
}

// Copies of the jib-plugin settings (jib-plugin/src/settings.kt). Keep names, types, defaults and KDoc aligned.

@Configurable
interface BaseImageSettings {
    /**
     * The base image reference. Defaults to `eclipse-temurin:<jreVersion>-jre`.
     *
     * - Tag only (`eclipse-temurin:25-jre`): every build picks up the latest patch release. Fresh, not reproducible.
     * - Pinned (`eclipse-temurin:25-jre@sha256:…`): reproducible builds. Update the digest on purpose (Renovate, Dependabot).
     */
    val image: String?

    /** Credentials used to pull the base image. */
    val auth: AuthSettings?

    /** Docker Credential Helper used to pull the base image. */
    val credHelper: CredHelperSettings?

    /** Platforms to build for. Multiple platforms require a registry base and target image (`publishImage`). Defaults to `linux/amd64`. */
    val platforms: List<PlatformSettings>
        get() = emptyList()
}

@Configurable
interface TargetImageSettings {
    /**
     * The target image reference, e.g. `docker.io/<user>/<repository>`. Defaults to the module name; required by `publishImage`.
     * Without a tag, the tag is the module version (`settings.publishing.version`), or `latest` without one.
     */
    val image: String?

    /** Additional tags applied to the target image. `latest` is only applied when listed (or when there is no version). */
    val tags: List<String>
        get() = emptyList()

    /** Credentials used to push the target image. */
    val auth: AuthSettings?

    /** Docker Credential Helper used to push the target image. */
    val credHelper: CredHelperSettings?
}

/** Prefer `docker login` (no settings needed): Jib reads the same credentials Docker uses. */
@Configurable
interface AuthSettings {
    val username: String

    /**
     * Name of the host environment variable holding the password or access token, e.g. `GHCR_TOKEN`. Fails if unset.
     * Unlike the Jib Gradle plugin there is no plaintext `password`, so a token never ends up in `module.yaml`.
     */
    val passwordFromHost: String
}

@Configurable
interface CredHelperSettings {
    /** The credential helper suffix (`desktop` for `docker-credential-desktop`) or an absolute path to it. */
    val helper: String

    /** Environment variables passed to the credential helper. */
    val environment: Map<String, String>
        get() = emptyMap()
}

@Configurable
interface PlatformSettings {
    val os: String
        get() = "linux"
    val architecture: String
        get() = "amd64"
}

@Configurable
interface ContainerSettings {
    /** The main class. Defaults to the main class configured or detected by the Kotlin Toolchain. */
    val mainClass: String?

    /** JVM flags passed to `java` in the default entrypoint. */
    val jvmFlags: List<String>
        get() = emptyList()

    /** Program arguments (the image `CMD`). */
    val args: List<String>?

    /**
     * Replaces the default `java` entrypoint; `jvmFlags` is then ignored, with a warning. `mainClass` and the classpath
     * settings still fill `/app/jib-main-class-file` and `/app/jib-classpath-file`, which the entrypoint can use:
     * `[sh, -c, 'exec java $JAVA_OPTS -cp @/app/jib-classpath-file @/app/jib-main-class-file']`.
     */
    val entrypoint: List<String>?

    /**
     * Environment variables set in the image, and so visible to anyone who can pull it. Never put secrets here; use
     * [RunSettings.environmentFromHost] for `runDocker` and the host's secret store in production.
     *
     * A server in a container must listen on `0.0.0.0`, not `localhost`. If your `application.yaml` reads the host
     * from an environment variable (for example `host: "$HOST:localhost"`), set it here: `HOST: 0.0.0.0`.
     */
    val environment: Map<String, String>
        get() = emptyMap()

    /** Paths in the container prepended to the computed classpath. */
    val extraClasspath: List<String>
        get() = emptyList()

    /**
     * Java 8 only: list every dependency JAR on the classpath instead of the `libs` directory wildcard, which keeps the
     * classpath order. From Java 9 the JARs are always listed, in `/app/jib-classpath-file`, so this has no effect (as in Jib).
     */
    val expandClasspathDependencies: Boolean
        get() = false

    /** Exposed ports, such as `8080`, `8080/udp` or `1000-1003`. Metadata only: `runDocker` publishes [RunSettings.ports]. */
    val ports: List<String>
        get() = emptyList()

    /** Volume mount points. */
    val volumes: List<String>
        get() = emptyList()

    /** Image labels. */
    val labels: Map<String, String>
        get() = emptyMap()

    /** Root directory of the application in the image. */
    val appRoot: String
        get() = "/app"

    /** The user (and optionally group) the container runs as. */
    val user: String?

    /** The working directory of the container. */
    val workingDirectory: String?

    /** The image manifest format. */
    val format: ImageFormatSetting
        get() = ImageFormatSetting.Docker

    /** Modification time of application files: `EPOCH_PLUS_SECOND` or an ISO 8601 date-time. */
    val filesModificationTime: String
        get() = "EPOCH_PLUS_SECOND"

    /** Image creation time: `EPOCH`, `USE_CURRENT_TIMESTAMP` or an ISO 8601 date-time. */
    val creationTime: String
        get() = "EPOCH"
}

@Configurable
interface ExtraDirectoriesSettings {
    /** Directories copied into the image. Unset: the module's `jib` directory, when it exists. `[]`: none. */
    val paths: List<ExtraDirectorySettings>?

    /**
     * Octal permissions by path or glob in the image, e.g. `/app/run.sh: 755` or `/app/data: 777`. Applies to files and
     * directories; an exact path wins, then the first matching glob (as in Jib). Defaults: files 644, directories 755.
     */
    val permissions: Map<String, String>
        get() = emptyMap()
}

@Configurable
interface ExtraDirectorySettings {
    /** Directory whose contents are copied, including empty folders. File symlinks are copied as their target; a directory symlink becomes an empty directory (as in Jib), with a warning. */
    val from: Path
    val into: String
        get() = "/"

    /** Globs relative to [from]; each file and directory is tested on its own. Parents of included files are created implicitly. */
    val includes: List<String>
        get() = emptyList()

    /** Globs relative to [from]. Excluding a directory doesn't exclude its contents; add a pattern ending in `**` for a whole subtree. */
    val excludes: List<String>
        get() = emptyList()
}

@Configurable
interface DockerClientSettings {
    /** Path to the `docker` executable, e.g. Podman's. Defaults to `docker` on the `PATH`. */
    val executable: String?

    /** Environment variables for the `docker` executable, e.g. `DOCKER_HOST`. */
    val environment: Map<String, String>
        get() = emptyMap()
}

@Configurable
interface OutputPathsSettings {
    val digest: Path?
    val imageId: Path?
    val imageJson: Path?

    /** Output of `buildImage`. */
    val tar: Path?
}

enum class ContainerizingModeSetting {
    @EnumValue("exploded") Exploded,
    @EnumValue("packaged") Packaged,
}

enum class ImageFormatSetting {
    @EnumValue("Docker") Docker,
    @EnumValue("OCI") OCI,
}
