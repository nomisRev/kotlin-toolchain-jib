package io.ktor.toolchain.jib

import com.google.cloud.tools.jib.api.buildplan.ImageFormat
import com.google.cloud.tools.jib.api.buildplan.Platform
import kotlin.io.path.createDirectories
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

class JibSettingsTest : TempDirTest() {
    @Test
    fun `build uses the Toolchain settings directly`() {
        val application = applicationSettings(mainClass = "app.Main")
        val container = containerSettings(user = "1000:1000")
        val build = jibBuild(application = application, container = container)

        assertSame(application, build.settings.application)
        assertSame(container, build.settings.container)
        val plan = build.plan()
        assertEquals("app.Main", plan.entrypoint!!.last())
        assertEquals("1000:1000", plan.user)
    }

    @Test
    fun `defaults follow the module`() {
        val build = jibBuild(from = baseImage(), to = targetImage(), targetJavaVersion = 25)

        assertEquals("eclipse-temurin:25-jre", build.baseImage)
        assertEquals("auth-demo:latest", build.targetImage)
        assertEquals(25, build.targetJavaVersion)
        val plan = build.plan()
        assertEquals(setOf(Platform("amd64", "linux")), plan.platforms)
        assertEquals(ImageFormat.Docker, plan.format)
        assertEquals("/app/classes", plan.contentOf("/app/jib-classpath-file"))
    }

    @Test
    fun `module version and additional tags reach the tar manifest`() {
        val build = jibBuild(to = targetImage("localhost:5000/demo", tags = listOf("stable")), moduleVersion = "1.0.1")
        val tar = tmp.resolve("image.tar")
        build.containerize(JibTarget.Tar(tar))

        val manifest = ImageTar.read(tar).manifest
        assertContains(manifest, "localhost:5000/demo:1.0.1")
        assertContains(manifest, "localhost:5000/demo:stable")
        assertEquals("localhost:5000/demo:rc1", jibBuild(to = targetImage("localhost:5000/demo:rc1"), moduleVersion = "1.0.1").targetImage)
    }

    @Test
    fun `from javaVersion picks the base image and release sets the target Java version`() {
        val build = jibBuild(from = baseImage(javaVersion = 25), javaRelease = 21)
        assertEquals("eclipse-temurin:25-jre", build.baseImage)
        assertEquals(21, build.targetJavaVersion)
    }

    @Test
    fun `a Java version older than the release is rejected`() {
        val error = assertFailsWith<IllegalArgumentException> {
            jibBuild(from = baseImage(javaVersion = 17), targetJavaVersion = 25, javaRelease = 21)
        }
        assertContains(error.message!!, "Java 17")
        assertContains(error.message!!, "Java 21")
        assertContains(error.message!!, "'from.javaVersion'")
    }

    @Test
    fun `duplicate platforms are deduplicated in order`() {
        val arm = platform("linux", "arm64")
        val amd = platform("linux", "amd64")
        val plan = jibBuild(from = baseImage("scratch", platforms = listOf(arm, amd, arm))).plan()

        assertEquals(listOf(Platform("arm64", "linux"), Platform("amd64", "linux")), plan.platforms.toList())
    }

    @Test
    fun `blank platform os or architecture is rejected`() {
        for (invalid in listOf(platform("", "amd64"), platform("linux", "  "))) {
            assertFailsWith<IllegalArgumentException> {
                jibBuild(from = baseImage("scratch", platforms = listOf(invalid))).plan()
            }
        }
    }

    @Test
    fun `extra directories are empty by default even if jib exists`() {
        tmp.resolve("jib").createDirectories()
        assertEquals(emptyList(), jibBuild().settings.extraDirectories.paths)
    }

    @Test
    fun `invalid permissions fail even when no extra directory exists`() {
        assertFailsWith<IllegalArgumentException> { jibBuild(extraPermissions = mapOf("/bin/start" to "798")).plan() }
    }

    @Test
    fun `packaged application and container settings reach the Jib plan`() {
        val plan = jibBuild(
            application = applicationSettings(mode = ApplicationModeSetting.Packaged, jvmFlags = listOf("-Xmx64m")),
            container = containerSettings(environment = mapOf("HOST" to "0.0.0.0"), format = ImageFormatSetting.OCI),
        ).plan()

        assertEquals("/app/classpath/*", plan.contentOf("/app/jib-classpath-file"))
        assertContains(plan.entrypoint!!, "-Xmx64m")
        assertEquals(mapOf("HOST" to "0.0.0.0"), plan.environment)
        assertEquals(ImageFormat.OCI, plan.format)
    }

    @Test
    fun `entrypoint validations enforce command consistency`() {
        for (mode in listOf(EntrypointModeSetting.Generated, EntrypointModeSetting.Inherit)) {
            assertFailsWith<IllegalArgumentException> {
                jibBuild(container = containerSettings(entrypoint = entrypointSettings(mode, listOf("sh"))))
            }
        }
        assertFailsWith<IllegalArgumentException> {
            jibBuild(container = containerSettings(entrypoint = entrypointSettings(EntrypointModeSetting.Custom)))
        }
        assertFailsWith<IllegalArgumentException> {
            jibBuild(
                application = applicationSettings(jvmFlags = listOf("-Xmx64m")),
                container = containerSettings(entrypoint = entrypointSettings(EntrypointModeSetting.Custom, listOf("sh"))),
            )
        }
    }
}
