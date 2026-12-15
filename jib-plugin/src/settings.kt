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

    /** Extra files added to the image root (`extraDirectories`). */
    val extraDirectories: ExtraDirectoriesSettings

    /** Image file metadata, permissions, ownership and modification times (`files`). */
    val files: FilesSettings

    /** The Docker client used by `loadImage` and `runDocker` (`dockerClient`). */
    val dockerClient: DockerClientSettings

    /** Tarball and metadata paths for `buildImage`. Defaults to its task output directory. */
    val outputPaths: OutputPathsSettings

    /** Allow pushing to and pulling from registries over plain HTTP (`allowInsecureRegistries`). */
    val allowInsecureRegistries: Boolean
        get() = false

    /** The container `runDocker` starts. Nothing here is stored in the image. */
    val run: RunSettings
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

    /** Platforms to build for. Multiple platforms require a registry base and target image. Defaults to `linux/amd64`. */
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
    /** Program arguments (the image `CMD`). Unset inherits base CMD, `[]` clears, a list replaces. */
    val args: List<String>?

    /** The container entrypoint configuration. */
    val entrypoint: EntrypointSettings?

    /** Environment variables set in the image. */
    val environment: Map<String, String>
        get() = emptyMap()

    /** Exposed ports (1–65535) or inclusive ascending ranges. TCP is the default. Example entries include 8080 and 1000-1003/udp. */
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
    /** Directories copied into the image. Unset: the module's `jib` directory, when it exists. `[]`: none. */
    val paths: List<ExtraDirectorySettings>?
}

@Configurable
interface FilesSettings {
    /** Modification time of application and extra files: `EPOCH_PLUS_SECOND` (default) or an ISO 8601 date-time. */
    val modificationTime: String
        get() = "EPOCH_PLUS_SECOND"

    /** Ordered rules for file permissions, ownership and modification times. */
    val rules: List<FileRuleSettings>
        get() = emptyList()
}

@Configurable
interface FileRuleSettings {
    /** Case-sensitive Unix path or glob. A single `*` stays within a path component and `**` spans directories. */
    val pattern: String

    /** Octal file permissions (e.g. `644`, `755`, `600`). */
    val permissions: String?
        get() = null

    /**
     * Prefer numeric `UID:GID` (e.g. `1001:1002`). An omitted group defaults to GID 0.
     * Jib stores user and group names in tar headers and leaves the corresponding numeric ID at 0.
     */
    val ownership: String?
        get() = null

    /** Modification time: `EPOCH_PLUS_SECOND`, `EPOCH`, `USE_CURRENT_TIMESTAMP`, or an ISO 8601 date-time string. */
    val modificationTime: String?
        get() = null
}

@Configurable
interface ExtraDirectorySettings {
    /**
     * Directory copied into the image, including empty folders. Selected file symlinks must resolve
     * within this directory. Directory symlinks become empty directories with a warning.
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

enum class ImageFormatSetting {
    @EnumValue("docker") Docker,
    @EnumValue("oci") OCI,
}
