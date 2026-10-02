package io.ktor.toolchain

import io.ktor.toolchain.jib.ModuleOutputs
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** `runDocker` (0004) and the `docker` settings mapping onto the shared Jib engine. */
class DockerTest {

    // 0004: dockerRunCommand

    @Test
    fun `docker run gets variable names only, values travel in the process environment`() {
        val run = dockerRunCommand(
            image = "app:1.0",
            portMappings = listOf("8080:8080/tcp"),
            runEnvironment = mapOf("JWT_SECRET" to "s3cr3t-value", "MODE" to "demo"),
        )

        assertEquals(listOf("docker", "run", "--rm", "-p", "8080:8080/tcp", "-e", "JWT_SECRET", "-e", "MODE", "app:1.0"), run.command)
        assertTrue(run.command.none { "s3cr3t-value" in it || "demo" in it })
        assertEquals(mapOf("JWT_SECRET" to "s3cr3t-value", "MODE" to "demo"), run.environment)
    }

    // 0004: resolveRunEnvironment

    @Test
    fun `an unset host variable is reported as missing, not passed`() {
        val resolved = resolveRunEnvironment(run = emptyMap(), host = mapOf("JWT_SECRET" to "JWT_SECRET")) { null }

        assertEquals(emptyMap(), resolved.values)
        assertEquals(mapOf("JWT_SECRET" to "JWT_SECRET"), resolved.missing)
    }

    @Test
    fun `a host variable can be renamed for the container`() {
        val resolved = resolveRunEnvironment(run = mapOf("MODE" to "demo"), host = mapOf("DB_PASSWORD" to "AVANS_DB_PASSWORD")) { name ->
            if (name == "AVANS_DB_PASSWORD") "pw" else null
        }

        assertEquals(mapOf("MODE" to "demo", "DB_PASSWORD" to "pw"), resolved.values)
        assertEquals(emptyMap(), resolved.missing)
    }

    @Test
    fun `the same name in run and host is rejected`() {
        val error = assertFailsWith<IllegalArgumentException> {
            resolveRunEnvironment(run = mapOf("X" to "1"), host = mapOf("X" to "X")) { "2" }
        }
        assertContains(error.message!!, "'docker.environment.run' and 'docker.environment.host'")
    }

    // The `docker` settings mapping

    private val module = ModuleOutputs(emptyList(), Path.of("app.jar"), Path.of("classes"), emptyList())

    private fun settings(
        jreVersion: Int? = null,
        customBaseImage: String? = null,
        platforms: List<String> = emptyList(),
        imageEnvironment: Map<String, String> = emptyMap(),
    ) = object : DockerSettings {
        override val jreVersion = jreVersion
        override val customBaseImage = customBaseImage
        override val platforms = platforms
        override val externalRegistry: ExternalRegistrySettings? = null
        override val imageTag = "1.0.1"
        override val localImageName = "auth-demo"
        override val environment = object : EnvironmentSettings {
            override val image = imageEnvironment
        }
    }

    @Test
    fun `defaults follow the module JDK`() {
        val build = settings().toBuild(module, moduleJdkVersion = 25, moduleJavaRelease = null, outputDir = Path.of("out"))

        assertEquals("eclipse-temurin:25-jre", build.from.reference)
        assertEquals(25, build.targetJavaVersion)
        assertEquals("auth-demo", build.to.reference)
        assertEquals(listOf("1.0.1"), build.tags)
    }

    @Test
    fun `jreVersion picks the base image and release sets the target Java version`() {
        val build = settings(jreVersion = 25).toBuild(module, moduleJdkVersion = 25, moduleJavaRelease = 21, outputDir = Path.of("out"))

        assertEquals("eclipse-temurin:25-jre", build.from.reference)
        assertEquals(21, build.targetJavaVersion)
    }

    @Test
    fun `a JRE older than the release is rejected`() {
        val error = assertFailsWith<IllegalArgumentException> {
            settings(jreVersion = 17).toBuild(module, moduleJdkVersion = 25, moduleJavaRelease = 21, outputDir = Path.of("out"))
        }
        assertContains(error.message!!, "JRE 17")
        assertContains(error.message!!, "Java 21")
    }

    @Test
    fun `customBaseImage replaces the default base image`() {
        val build = settings(customBaseImage = "gcr.io/distroless/java25").toBuild(module, 25, null, Path.of("out"))

        assertEquals("gcr.io/distroless/java25", build.from.reference)
    }

    @Test
    fun `platforms are parsed as os and architecture, and invalid ones are rejected`() {
        val build = settings(platforms = listOf("linux/arm64", "linux/amd64")).toBuild(module, 25, null, Path.of("out"))
        assertEquals(listOf("linux" to "arm64", "linux" to "amd64"), build.platforms)

        val error = assertFailsWith<IllegalStateException> { settings(platforms = listOf("linux")).toBuild(module, 25, null, Path.of("out")) }
        assertContains(error.message!!, "Invalid platform 'linux'")
    }

    @Test
    fun `environment image becomes the image environment`() {
        val build = settings(imageEnvironment = mapOf("HOST" to "0.0.0.0")).toBuild(module, 25, null, Path.of("out"))

        assertEquals(mapOf("HOST" to "0.0.0.0"), build.container.environment)
    }
}
