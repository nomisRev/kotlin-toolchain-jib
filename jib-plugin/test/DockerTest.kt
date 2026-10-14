package io.ktor.toolchain.jib

import com.google.cloud.tools.jib.api.buildplan.ImageFormat
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** `runDocker` and the `jib` settings mapping onto the shared Jib engine (0004, 0011, 0012, 0023). */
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
        assertContains(error.message!!, "'run.environment' and 'run.environmentFromHost'")
    }

    // The settings mapping

    private val tmp: Path = createTempDirectory("jib-docker-test")

    @AfterTest
    fun deleteTmp() {
        tmp.toFile().deleteRecursively()
    }

    private val module = ModuleOutputs(emptyList(), Path.of("app.jar"), Path.of("classes"), emptyList())

    private fun values(
        from: BaseImageSettings = baseImage(),
        to: TargetImageSettings = targetImage(),
        application: ApplicationSettings = applicationSettings(),
        container: ContainerSettings = containerSettings(),
        extraDirectories: ExtraDirectoriesSettings = extraDirectoriesSettings(),
    ) = JibSettingsValues(from, to, application, container, extraDirectories, outputPaths(), allowInsecureRegistries = false)

    private fun JibSettingsValues.build(moduleJdkVersion: Int = 25, moduleJavaRelease: Int? = null, moduleVersion: String? = null) =
        toBuild(module, tmp.resolve("jib"), "auth-demo", moduleVersion, moduleJdkVersion, moduleJavaRelease, tmp.resolve("out"))

    @Test
    fun `defaults follow the module`() {
        val build = values().build(moduleJdkVersion = 25)

        assertEquals("eclipse-temurin:25-jre", build.from.reference)
        assertEquals(25, build.targetJavaVersion)
        assertEquals("auth-demo:latest", build.to.reference)
        assertEquals(emptyList(), build.tags)
        assertEquals(listOf(JibPlatform("linux", "amd64")), build.platforms)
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
    fun `from javaVersion picks the base image and release sets the target Java version`() {
        val build = values(from = baseImage(javaVersion = 25)).build(moduleJdkVersion = 25, moduleJavaRelease = 21)

        assertEquals("eclipse-temurin:25-jre", build.from.reference)
        assertEquals(21, build.targetJavaVersion)
    }

    @Test
    fun `a Java version older than the release is rejected`() {
        val error = assertFailsWith<IllegalArgumentException> {
            values(from = baseImage(javaVersion = 17)).build(moduleJdkVersion = 25, moduleJavaRelease = 21)
        }
        assertContains(error.message!!, "Java 17")
        assertContains(error.message!!, "Java 21")
        assertContains(error.message!!, "'from.javaVersion'")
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
        assertEquals(listOf(JibPlatform("linux", "arm64"), JibPlatform("linux", "amd64")), build.platforms)
    }

    @Test
    fun `duplicate platforms are deduplicated in order`() {
        val build = values(
            from = baseImage(
                platforms = listOf(
                    platform("linux", "amd64"),
                    platform("linux", "arm64"),
                    platform("linux", "amd64"),
                ),
            ),
        ).build()

        assertEquals(listOf(JibPlatform("linux", "amd64"), JibPlatform("linux", "arm64")), build.platforms)
    }

    @Test
    fun `blank platform os or architecture is rejected`() {
        assertFailsWith<IllegalArgumentException> {
            values(from = baseImage(platforms = listOf(platform("", "amd64")))).build()
        }
        assertFailsWith<IllegalArgumentException> {
            values(from = baseImage(platforms = listOf(platform("linux", "  ")))).build()
        }
    }

    @Test
    fun `multi-platform builds fail early for local and tarball operations`() {
        val multiBuild = values(
            from = baseImage(platforms = listOf(platform("linux", "amd64"), platform("linux", "arm64"))),
        ).build()

        val errTar = assertFailsWith<IllegalArgumentException> {
            multiBuild.containerize(JibTarget.Tar(tmp.resolve("out.tar")))
        }
        assertContains(errTar.message!!, "Building multiple platforms (linux/amd64, linux/arm64) is not supported")
        assertContains(errTar.message!!, "publishImage")

        val errDaemon = assertFailsWith<IllegalArgumentException> {
            multiBuild.containerize(JibTarget.DockerDaemon())
        }
        assertContains(errDaemon.message!!, "Building multiple platforms (linux/amd64, linux/arm64) is not supported")
        assertContains(errDaemon.message!!, "publishImage")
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
            application = applicationSettings(
                jvmFlags = listOf("-XX:MaxRAMPercentage=75"),
                mode = ApplicationModeSetting.Packaged,
            ),
            container = containerSettings(
                environment = mapOf("HOST" to "0.0.0.0"),
                user = "1000:1000",
                format = ImageFormatSetting.OCI,
            ),
        ).build()

        assertEquals(listOf("-XX:MaxRAMPercentage=75"), build.application.jvmFlags)
        assertEquals(mapOf("HOST" to "0.0.0.0"), build.container.environment)
        assertEquals("1000:1000", build.container.user)
        assertEquals(ImageFormat.OCI, build.container.format)
        assertEquals(ApplicationModeSetting.Packaged, build.application.mode)
    }

    @Test
    fun `the module's jib directory is the default extra directory, an empty list means none`() {
        assertEquals(emptyList(), values().build().extraDirectories)

        tmp.resolve("jib").createDirectories()
        assertEquals(listOf(ExtraDirectory(tmp.resolve("jib"))), values().build().extraDirectories)
        assertEquals(emptyList(), values(extraDirectories = extraDirectoriesSettings(paths = emptyList())).build().extraDirectories)
    }

    @Test
    fun `entrypoint validations enforce command consistency`() {
        assertFailsWith<IllegalArgumentException> {
            values(
                container = containerSettings(
                    entrypoint = entrypointSettings(mode = EntrypointModeSetting.Generated, command = listOf("sh")),
                ),
            ).build()
        }

        assertFailsWith<IllegalArgumentException> {
            values(
                container = containerSettings(
                    entrypoint = entrypointSettings(mode = EntrypointModeSetting.Inherit, command = listOf("sh")),
                ),
            ).build()
        }

        assertFailsWith<IllegalArgumentException> {
            values(
                container = containerSettings(
                    entrypoint = entrypointSettings(mode = EntrypointModeSetting.Custom, command = emptyList()),
                ),
            ).build()
        }

        assertFailsWith<IllegalArgumentException> {
            values(
                application = applicationSettings(jvmFlags = listOf("-Xmx64m")),
                container = containerSettings(
                    entrypoint = entrypointSettings(mode = EntrypointModeSetting.Custom, command = listOf("sh")),
                ),
            ).build()
        }
    }
}

private fun baseImage(
    image: String? = null,
    javaVersion: Int? = null,
    auth: AuthSettings? = null,
    platforms: List<PlatformSettings> = emptyList(),
) = object : BaseImageSettings {
    override val image = image
    override val javaVersion = javaVersion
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
    auth: AuthSettings? = null,
    credHelper: CredHelperSettings? = null,
) = object : TargetImageSettings {
    override val image = image
    override val tags = tags
    override val auth = auth
    override val credHelper = credHelper
}

private fun applicationSettings(
    layout: ApplicationLayoutSetting = ApplicationLayoutSetting.Jvm,
    mode: ApplicationModeSetting = ApplicationModeSetting.Exploded,
    root: String = "/app",
    mainClass: String? = null,
    jvmFlags: List<String> = emptyList(),
    extraClasspath: List<String> = emptyList(),
) = object : ApplicationSettings {
    override val layout = layout
    override val mode = mode
    override val root = root
    override val mainClass = mainClass
    override val jvmFlags = jvmFlags
    override val extraClasspath = extraClasspath
}

private fun containerSettings(
    args: List<String>? = null,
    entrypoint: EntrypointSettings? = null,
    environment: Map<String, String> = emptyMap(),
    ports: List<String> = emptyList(),
    volumes: List<String> = emptyList(),
    labels: Map<String, String> = emptyMap(),
    user: String? = null,
    workingDirectory: String? = null,
    format: ImageFormatSetting = ImageFormatSetting.Docker,
    filesModificationTime: String = "EPOCH_PLUS_SECOND",
    creationTime: String = "EPOCH",
) = object : ContainerSettings {
    override val args = args
    override val entrypoint = entrypoint
    override val environment = environment
    override val ports = ports
    override val volumes = volumes
    override val labels = labels
    override val user = user
    override val workingDirectory = workingDirectory
    override val format = format
    override val filesModificationTime = filesModificationTime
    override val creationTime = creationTime
}

private fun entrypointSettings(
    mode: EntrypointModeSetting? = null,
    command: List<String> = emptyList(),
) = object : EntrypointSettings {
    override val mode = mode
    override val command = command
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
