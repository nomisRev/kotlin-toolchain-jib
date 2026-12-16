package io.ktor.toolchain.jib

import org.jetbrains.amper.plugins.Configurable
import org.jetbrains.amper.plugins.EnumValue
import java.nio.file.Path

/**
 * Canonical image settings for the Jib plugin.
 */
@Configurable
interface JibSettings {
    /** The base image (`from`). */
    val from: BaseImageSettings

    /** The target image (`to`). */
    val to: TargetImageSettings

    /** The application packaging and runtime settings (`application`). */
    val application: ApplicationSettings

    /** The container configuration (`container`). */
    val container: ContainerSettings

    /** Extra files copied into the image (`extraDirectories`). */
    val extraDirectories: ExtraDirectoriesSettings

    /** The Docker client used by `loadImage` (`dockerClient`). */
    val dockerClient: DockerClientSettings

    /** Tarball and metadata paths for `buildImage`. Defaults to its task output directory. */
    val outputPaths: OutputPathsSettings

    /** Allow pushing to and pulling from registries over plain HTTP (`allowInsecureRegistries`). */
    val allowInsecureRegistries: Boolean
        get() = false
}

@Configurable
interface BaseImageSettings {
    /**
     * The base image reference. Defaults to `eclipse-temurin:<javaVersion>-jre` for the module JDK version.
     *
     * - Tag only (`eclipse-temurin:25-jre`): every build picks up the latest patch release. Fresh, not reproducible.
     * - Pinned (`eclipse-temurin:25-jre@sha256:…`): reproducible builds. Update the digest on purpose (Renovate, Dependabot).
     */
    val image: String?

    /**
     * The Java version of the image: picks the default base image `eclipse-temurin:<javaVersion>-jre`, and tells the
     * check against `settings.jvm.release` what a custom [image] provides. Defaults to the module JDK version.
     */
    val javaVersion: Int?

    /** Credentials used to pull the base image. */
    val auth: AuthSettings?

    /** Docker Credential Helper used to pull the base image. */
    val credHelper: CredHelperSettings?

    /** Platforms for Jib, defaulting to `linux/amd64`. Tar output requires one platform. Docker loads one matching image or the first available. */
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
    /** A credential helper suffix (`desktop`), full name (`docker-credential-desktop`) or absolute path. */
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
interface ApplicationSettings {
    /** Application layout: `jvm` (default). */
    val layout: ApplicationLayoutSetting
        get() = ApplicationLayoutSetting.Jvm

    /** Packaging mode: `exploded` (default) or `packaged`. */
    val mode: ApplicationModeSetting
        get() = ApplicationModeSetting.Exploded

    /** Root directory of the application in the image. Defaults to `/app` for JVM layout. */
    val root: String
        get() = "/app"

    /** The main class. Defaults to the main class configured or detected by the Kotlin Toolchain. */
    val mainClass: String?

    /** JVM flags passed to `java` in the default entrypoint. */
    val jvmFlags: List<String>
        get() = emptyList()

    /** Paths in the container prepended to the computed classpath. */
    val extraClasspath: List<String>
        get() = emptyList()
}

enum class ApplicationLayoutSetting {
    @EnumValue("jvm") Jvm,
}

enum class ApplicationModeSetting {
    @EnumValue("exploded") Exploded,
    @EnumValue("packaged") Packaged,
}

@Configurable
interface ContainerSettings {
    /** Unset arguments inherit the base CMD only in `inherit` mode. An empty list clears it and a nonempty list replaces it. */
    val args: List<String>?

    /** The container entrypoint configuration. */
    val entrypoint: EntrypointSettings?

    /** Environment variables set in the image. */
    val environment: Map<String, String>
        get() = emptyMap()

    /** Jib port specifications such as `8080` or `1000-1003/udp`. Use lowercase protocols and no whitespace. TCP is the default. */
    val ports: List<String>
        get() = emptyList()

    /** Volume mount points. */
    val volumes: List<String>
        get() = emptyList()

    /** Image labels. */
    val labels: Map<String, String>
        get() = emptyMap()

    /** The user (and optionally group) the container runs as. */
    val user: String?

    /** The working directory of the container. */
    val workingDirectory: String?

    /** The image manifest format. */
    val format: ImageFormatSetting
        get() = ImageFormatSetting.Docker

    /** Image creation time: `EPOCH`, `USE_CURRENT_TIMESTAMP` or an ISO 8601 date-time. */
    val creationTime: String
        get() = "EPOCH"
}

@Configurable
interface EntrypointSettings {
    /** Entrypoint mode: `generated`, `inherit`, or `custom`. Defaults to `generated` for JVM layout. */
    val mode: EntrypointModeSetting?

    /** Command for `custom` mode only. */
    val command: List<String>
        get() = emptyList()
}

enum class EntrypointModeSetting {
    @EnumValue("generated") Generated,
    @EnumValue("inherit") Inherit,
    @EnumValue("custom") Custom,
}

@Configurable
interface ExtraDirectoriesSettings {
    /** Only explicitly listed directories are copied. Each destination defaults to the image root. */
    val paths: List<ExtraDirectorySettings>
        get() = emptyList()

    /** Octal permissions for extra files and directories. Exact image paths win, then the first matching glob. */
    val permissions: Map<String, String>
        get() = emptyMap()
}

@Configurable
interface ExtraDirectorySettings {
    /**
     * Directory copied into the image, including empty folders. File symlinks copy their targets
     * even outside this directory. Directory symlinks become empty directories.
     */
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
    /** Path to the `docker` executable. Defaults to `docker` on the `PATH`. */
    val executable: String?

    /** Environment variables for the `docker` executable. */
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

enum class ImageFormatSetting {
    @EnumValue("docker") Docker,
    @EnumValue("oci") OCI,
}
