package io.ktor.toolchain

import com.google.cloud.tools.jib.api.buildplan.ImageFormat
import io.ktor.toolchain.jib.ExtraDirectory
import io.ktor.toolchain.jib.ModuleOutputs
import io.ktor.toolchain.jib.RegistryCredentials
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** `runDocker` (0004) and the `docker` settings mapping onto the shared Jib engine (0011, 0012). */
class DockerTest {

    // 0004: dockerRunCommand

    @Test
    fun `docker run gets variable names only, values travel in the process environment`() {
        val run = dockerRunCommand(
            image = "app:1.0",
            portMappings = listOf("8080:8080"),
            runEnvironment = mapOf("JWT_SECRET" to "s3cr3t-value", "MODE" to "demo"),
        )

        assertEquals(listOf("docker", "run", "--rm", "-p", "8080:8080", "-e", "JWT_SECRET", "-e", "MODE", "app:1.0"), run.command)
        assertTrue(run.command.none { "s3cr3t-value" in it || "demo" in it })
        assertEquals(mapOf("JWT_SECRET" to "s3cr3t-value", "MODE" to "demo"), run.environment)
    }

    @Test
    fun `the runDocker container is named after the module`() {
        val run = dockerRunCommand(name = "auth-demo", image = "app:1.0", portMappings = emptyList(), runEnvironment = emptyMap())

        assertEquals(listOf("docker", "run", "--rm", "--name", "auth-demo", "app:1.0"), run.command)
    }

    @Test
    fun `docker run uses the configured client and no ports when none are mapped`() {
        val run = dockerRunCommand(executable = "podman", image = "app:1.0", portMappings = emptyList(), runEnvironment = emptyMap())

        assertEquals(listOf("podman", "run", "--rm", "app:1.0"), run.command)
    }

    // 0004: resolveRunEnvironment

    @Test
    fun `an unset host variable is reported as missing, not passed`() {
        val resolved = resolveRunEnvironment(environment = emptyMap(), environmentFromHost = mapOf("JWT_SECRET" to "JWT_SECRET")) { null }

        assertEquals(emptyMap(), resolved.values)
        assertEquals(mapOf("JWT_SECRET" to "JWT_SECRET"), resolved.missing)
    }

    @Test
    fun `a host variable can be renamed for the container`() {
        val resolved = resolveRunEnvironment(environment = mapOf("MODE" to "demo"), environmentFromHost = mapOf("DB_PASSWORD" to "AVANS_DB_PASSWORD")) { name ->
            if (name == "AVANS_DB_PASSWORD") "pw" else null
        }

        assertEquals(mapOf("MODE" to "demo", "DB_PASSWORD" to "pw"), resolved.values)
        assertEquals(emptyMap(), resolved.missing)
    }

    @Test
    fun `a run variable the docker CLI would read is rejected`() {
        val error = assertFailsWith<IllegalArgumentException> {
            resolveRunEnvironment(environment = mapOf("DOCKER_HOST" to "tcp://dind:2375"), environmentFromHost = emptyMap()) { null }
        }
        assertContains(error.message!!, "DOCKER_HOST")
        assertFailsWith<IllegalArgumentException> {
            resolveRunEnvironment(emptyMap(), mapOf("PROXY" to "PROXY"), dockerClientEnvironment = mapOf("PROXY" to "x")) { null }
        }
    }

    @Test
    fun `unset run ports publish 8080, an empty list publishes nothing`() {
        assertEquals(listOf("8080:8080"), runPorts(null))
        assertEquals(emptyList(), runPorts(emptyList()))
        assertEquals(listOf("8081:8080"), runPorts(listOf("8081:8080")))
    }

    @Test
    fun `the same name in environment and environmentFromHost is rejected`() {
        val error = assertFailsWith<IllegalArgumentException> {
            resolveRunEnvironment(environment = mapOf("X" to "1"), environmentFromHost = mapOf("X" to "X")) { "2" }
        }
        assertContains(error.message!!, "'docker.run.environment' and 'docker.run.environmentFromHost'")
    }

    // The `docker` settings mapping

    private val tmp: Path = createTempDirectory("ktor-plugin-test")

    @AfterTest
    fun deleteTmp() {
        tmp.toFile().deleteRecursively()
    }

    private val module = ModuleOutputs(emptyList(), Path.of("app.jar"), Path.of("classes"), emptyList())

    private fun values(
        jreVersion: Int? = null,
        from: BaseImageSettings = baseImage(),
        to: TargetImageSettings = targetImage(),
        container: ContainerSettings = containerSettings(),
        extraDirectories: ExtraDirectoriesSettings = extraDirectoriesSettings(),
        containerizingMode: ContainerizingModeSetting = ContainerizingModeSetting.Exploded,
    ) = ImageSettingsValues(jreVersion, from, to, container, extraDirectories, outputPaths(), allowInsecureRegistries = false, containerizingMode)

    private fun ImageSettingsValues.build(moduleJdkVersion: Int = 25, moduleJavaRelease: Int? = null, moduleVersion: String? = null) =
        toBuild(module, tmp.resolve("jib"), "auth-demo", moduleVersion, moduleJdkVersion, moduleJavaRelease, tmp.resolve("out"))

    @Test
    fun `defaults follow the module`() {
        val build = values().build(moduleJdkVersion = 25)

        assertEquals("eclipse-temurin:25-jre", build.from.reference)
        assertEquals(25, build.targetJavaVersion)
        assertEquals("auth-demo:latest", build.to.reference)
        assertEquals(emptyList(), build.tags)
        assertEquals(emptyList(), build.platforms)
        assertEquals(ImageFormat.Docker, build.container.format)
        assertEquals(tmp.resolve("out/jib-image.digest"), build.outputPaths.digest)
        assertEquals(tmp.resolve("_auth-demo_jib-cache"), build.applicationCacheDir)
        assertEquals("name from the module, latest: no settings.publishing.version", build.toOrigin)
    }

    @Test
    fun `the module version tags the image, an explicit tag wins`() {
        assertEquals("auth-demo:1.0.1", values().build(moduleVersion = "1.0.1").to.reference)
        assertEquals("docker.io/me/app:1.0.1", values(to = targetImage("docker.io/me/app")).build(moduleVersion = "1.0.1").to.reference)
        assertEquals("docker.io/me/app:rc1", values(to = targetImage("docker.io/me/app:rc1")).build(moduleVersion = "1.0.1").to.reference)
        assertEquals(listOf("latest"), values(to = targetImage("docker.io/me/app", tags = listOf("latest"))).build().tags)
    }

    @Test
    fun `jreVersion picks the base image and release sets the target Java version`() {
        val build = values(jreVersion = 25).build(moduleJdkVersion = 25, moduleJavaRelease = 21)

        assertEquals("eclipse-temurin:25-jre", build.from.reference)
        assertEquals(21, build.targetJavaVersion)
    }

    @Test
    fun `a JRE older than the release is rejected`() {
        val error = assertFailsWith<IllegalArgumentException> {
            values(jreVersion = 17).build(moduleJdkVersion = 25, moduleJavaRelease = 21)
        }
        assertContains(error.message!!, "JRE 17")
        assertContains(error.message!!, "Java 21")
        assertContains(error.message!!, "'docker.jreVersion'")
    }

    @Test
    fun `from sets the base image, credentials and platforms`() {
        val auth = object : AuthSettings {
            override val username = "ci-bot"
            override val passwordFromHost = "BASE_TOKEN"
        }
        val build = values(
            from = baseImage(
                image = "gcr.io/distroless/java21-debian12",
                auth = auth,
                platforms = listOf(platform("linux", "arm64"), platform("linux", "amd64")),
            ),
        ).build()

        assertEquals("gcr.io/distroless/java21-debian12", build.from.reference)
        assertEquals(RegistryCredentials(username = "ci-bot", passwordFromHost = "BASE_TOKEN"), build.from.credentials)
        assertEquals(listOf("linux" to "arm64", "linux" to "amd64"), build.platforms)
    }

    @Test
    fun `to credentials come from a credential helper`() {
        val helper = object : CredHelperSettings {
            override val helper = "ecr-login"
            override val environment = mapOf("AWS_PROFILE" to "deploy")
        }
        val build = values(to = targetImage("123.dkr.ecr.eu-west-1.amazonaws.com/app", credHelper = helper)).build()

        assertEquals(RegistryCredentials(credHelper = "ecr-login", credHelperEnvironment = mapOf("AWS_PROFILE" to "deploy")), build.to.credentials)
    }

    @Test
    fun `container settings and packaged mode are passed through`() {
        val build = values(
            container = containerSettings(
                jvmFlags = listOf("-XX:MaxRAMPercentage=75"),
                environment = mapOf("HOST" to "0.0.0.0"),
                user = "1000:1000",
                format = ImageFormatSetting.OCI,
            ),
            containerizingMode = ContainerizingModeSetting.Packaged,
        ).build()

        assertEquals(listOf("-XX:MaxRAMPercentage=75"), build.container.jvmFlags)
        assertEquals(mapOf("HOST" to "0.0.0.0"), build.container.environment)
        assertEquals("1000:1000", build.container.user)
        assertEquals(ImageFormat.OCI, build.container.format)
        assertTrue(build.packaged)
    }

    @Test
    fun `the module's jib directory is the default extra directory, an empty list means none`() {
        assertEquals(emptyList(), values().build().extraDirectories)

        tmp.resolve("jib").createDirectories()
        assertEquals(listOf(ExtraDirectory(tmp.resolve("jib"))), values().build().extraDirectories)
        assertEquals(emptyList(), values(extraDirectories = extraDirectoriesSettings(paths = emptyList())).build().extraDirectories)
    }
}

private fun baseImage(
    image: String? = null,
    auth: AuthSettings? = null,
    platforms: List<PlatformSettings> = emptyList(),
) = object : BaseImageSettings {
    override val image = image
    override val auth = auth
    override val credHelper: CredHelperSettings? = null
    override val platforms = platforms
}

private fun platform(os: String, architecture: String) = object : PlatformSettings {
    override val os = os
    override val architecture = architecture
}

private fun targetImage(
    image: String? = null,
    tags: List<String> = emptyList(),
    credHelper: CredHelperSettings? = null,
) = object : TargetImageSettings {
    override val image = image
    override val tags = tags
    override val auth: AuthSettings? = null
    override val credHelper = credHelper
}

private fun containerSettings(
    jvmFlags: List<String> = emptyList(),
    environment: Map<String, String> = emptyMap(),
    user: String? = null,
    format: ImageFormatSetting = ImageFormatSetting.Docker,
) = object : ContainerSettings {
    override val mainClass: String? = null
    override val jvmFlags = jvmFlags
    override val args: List<String>? = null
    override val entrypoint: List<String>? = null
    override val environment = environment
    override val user = user
    override val workingDirectory: String? = null
    override val format = format
}

private fun extraDirectoriesSettings(paths: List<ExtraDirectorySettings>? = null) = object : ExtraDirectoriesSettings {
    override val paths = paths
}

private fun outputPaths() = object : OutputPathsSettings {
    override val digest: Path? = null
    override val imageId: Path? = null
    override val imageJson: Path? = null
    override val tar: Path? = null
}
