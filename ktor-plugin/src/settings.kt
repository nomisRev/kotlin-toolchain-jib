package io.ktor.toolchain

import org.jetbrains.amper.plugins.Configurable
import org.jetbrains.amper.plugins.EnumValue

/**
 * Mirrors the `ktor { }` extension of the Ktor Gradle plugin.
 *
 * Only `docker` needs a plugin: the Kotlin Toolchain covers `ktor.development` (`kotlin run` with `settings.ktor`),
 * `fatJar` (`kotlin package -f executable-jar`), the BOM (`settings.ktor.applyBom`) and the OpenAPI compiler plugin
 * (`settings.kotlin.compilerPlugins`) natively.
 */
@Configurable
interface KtorSettings {
    /** Mirrors `ktor.docker`. Images are built with Jib, see the `jib-plugin` for the full Jib configuration. */
    val docker: DockerSettings
}

@Configurable
interface DockerSettings {
    /** The JRE version of the image. Defaults to the module JDK version (`settings.jvm.jdk.version`). */
    val jreVersion: Int?

    /** The tag applied to the image, in addition to `latest`. */
    val imageTag: String
        get() = "latest"

    /** The image name used by `buildImage`, `publishImageToLocalRegistry` and `runDocker`. */
    val localImageName: String
        get() = "ktor-docker-image"

    /** A base image to use instead of `eclipse-temurin:<jreVersion>-jre`. Set [jreVersion] to the Java version it provides. */
    val customBaseImage: String?

    /**
     * Platforms to build for, such as `linux/amd64` and `linux/arm64`. Defaults to `linux/amd64`, like Jib.
     * Multiple platforms are only supported by `publishImage`; a Docker daemon or tarball holds a single platform.
     */
    val platforms: List<String>
        get() = emptyList()

    /** Allow pulling and pushing over plain HTTP, like `jib.allowInsecureRegistries`. */
    val allowInsecureRegistries: Boolean
        get() = false

    /** The registry `publishImage` pushes to. */
    val externalRegistry: ExternalRegistrySettings?

    /** Port mappings for `runDocker`. */
    val portMappings: List<PortMappingSettings>
        get() = emptyList()

    /** Environment variables of the container, grouped by where their value comes from. */
    val environment: EnvironmentSettings
}

/**
 * Every group maps a container variable name to a value; the group decides what the value means.
 * A name may appear in [run] or [host], not both. [run] and [host] override [image] for `runDocker`.
 */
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

    /** Set only on the container started by `runDocker`, never stored in the image. Committed with `module.yaml`, so no secrets. */
    val run: Map<String, String>
        get() = emptyMap()

    /**
     * Container variable name to host variable name, forwarded by `runDocker`, e.g. `DB_PASSWORD: AVANS_DB_PASSWORD`.
     * Use the same name on both sides to forward as is (`JWT_SECRET: JWT_SECRET`). The way to pass secrets.
     */
    val host: Map<String, String>
        get() = emptyMap()
}

/**
 * The image name is `hostname/namespace/project`, where [hostname] and [namespace] are optional.
 * Docker Hub is `namespace: <user>`, Google Container Registry is `hostname: gcr.io, namespace: <gcp-project>`.
 */
@Configurable
interface ExternalRegistrySettings {
    val project: String
    val hostname: String?
    val namespace: String?

    /** Prefer `docker login` (no settings needed). Otherwise set [username] plus [passwordFromHost]. */
    val username: String?

    /** Name of the host environment variable holding the password or access token, e.g. `GHCR_TOKEN`. Fails if unset. */
    val passwordFromHost: String?

    /** Docker Credential Helper to use instead of [username] and [passwordFromHost]. */
    val credHelper: String?
}

@Configurable
interface PortMappingSettings {
    val outsideDocker: Int
    val insideDocker: Int?
    val protocol: PortProtocol
        get() = PortProtocol.Tcp
}

enum class PortProtocol {
    @EnumValue("tcp") Tcp,
    @EnumValue("udp") Udp,
}
