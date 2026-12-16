package io.ktor.toolchain.jib

import java.nio.file.NoSuchFileException
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Main class (0006), placement-based classpath and argument files (0007), missing entries (0008), Java 9+ argfile (0016), entrypoint modes (0023). */
class EntrypointTest : TempDirTest() {

    // 0006, 0023

    @Test
    fun `custom entrypoint works with a JAR without Main-Class`() {
        val plan = jibBuild(
            appJar = jar("module/lib.jar"),
            container = containerSettings(entrypoint = entrypointSettings(EntrypointModeSetting.Custom, listOf("/bin/sh", "-c", "echo ok"))),
        ).plan()

        assertEquals(listOf("/bin/sh", "-c", "echo ok"), plan.entrypoint)
        assertNull(plan.entryOrNull("/app/jib-main-class-file"))
        plan.entry("/app/jib-classpath-file")
    }

    @Test
    fun `default entrypoint without any main class fails with the Toolchain options`() {
        val error = assertFailsWith<IllegalArgumentException> { jibBuild(appJar = jar("module/lib.jar")).plan() }

        assertContains(error.message!!, "No main class in lib.jar")
        assertContains(error.message!!, "application.mainClass")
        assertContains(error.message!!, "settings.jvm.mainClass")
        assertContains(error.message!!, "main.kt")
    }

    @Test
    fun `the main class comes from the manifest the Toolchain wrote`() {
        val plan = jibBuild().plan()

        assertEquals("app.MainKt", plan.entrypoint!!.last())
        assertEquals("app.MainKt", plan.contentOf("/app/jib-main-class-file"))
    }

    @Test
    fun `application mainClass overrides the manifest`() {
        val plan = jibBuild(application = applicationSettings(mainClass = "other.Main")).plan()

        assertEquals("other.Main", plan.entrypoint!!.last())
        assertEquals("other.Main", plan.contentOf("/app/jib-main-class-file"))
    }

    @Test
    fun `mainClassOf is null for a JAR without Main-Class`() {
        assertNull(mainClassOf(jar("lib.jar")))
        assertEquals("app.MainKt", mainClassOf(jar("app.jar", mainClass = "app.MainKt")))
    }

    // 0007, 0023

    @Test
    fun `expanded classpath follows Jib's renaming when JAR names collide, in classpath order`() {
        val a = jar("a/common-1.0.jar", entries = mapOf("a/A.class" to ByteArray(3)))
        val b = jar("b/common-1.0.jar", entries = mapOf("b/B.class" to ByteArray(40)))
        val plan = jibBuild(
            dependencies = listOf(a, b),
            targetJavaVersion = 8,
        ).plan()

        val classpath = plan.entrypoint!!.let { it[it.indexOf("-cp") + 1] }.split(":")
        val libs = classpath.filter { it.startsWith("/app/libs/") }
        assertEquals(2, libs.toSet().size, "both JARs must get their own path: $libs")
        // Every entry is a real file in the image, and the order follows the runtime classpath.
        assertEquals(listOf(a, b), libs.map { plan.entry(it).sourceFile })
    }

    @Test
    fun `jib-classpath-file equals the -cp argument on Java 8`() {
        val plan = jibBuild(dependencies = listOf(jar("lib/dep.jar")), targetJavaVersion = 8).plan()

        val cp = plan.entrypoint!!.let { it[it.indexOf("-cp") + 1] }
        assertEquals(cp, plan.contentOf("/app/jib-classpath-file"))
    }

    @Test
    fun `argument files use the fixed modification time`() {
        val plan = jibBuild().plan()

        assertEquals(java.time.Instant.ofEpochSecond(1), plan.entry("/app/jib-classpath-file").modificationTime)
        assertEquals(java.time.Instant.ofEpochSecond(1), plan.entry("/app/jib-main-class-file").modificationTime)
    }

    @Test
    fun `custom entrypoint still fills the argument files`() {
        val plan = jibBuild(
            application = applicationSettings(
                mainClass = "custom.Main",
                extraClasspath = listOf("/extra"),
            ),
            container = containerSettings(
                entrypoint = entrypointSettings(EntrypointModeSetting.Custom, listOf("sh")),
            ),
        ).plan()

        assertEquals("custom.Main", plan.contentOf("/app/jib-main-class-file"))
        assertTrue(plan.contentOf("/app/jib-classpath-file").startsWith("/extra:"))
    }

    @Test
    fun `inherit entrypoint leaves entrypoint null so base image ENTRYPOINT is inherited`() {
        val plan = jibBuild(
            container = containerSettings(
                entrypoint = entrypointSettings(EntrypointModeSetting.Inherit),
            ),
        ).plan()

        assertNull(plan.entrypoint)
        plan.entry("/app/jib-classpath-file")
    }

    @Test
    fun `container args unset inherits base CMD, empty list clears, list replaces`() {
        val unsetPlan = jibBuild(container = containerSettings(args = null)).plan()
        assertNull(unsetPlan.cmd)

        val clearedPlan = jibBuild(container = containerSettings(args = emptyList())).plan()
        assertEquals(emptyList<String>(), clearedPlan.cmd)

        val replacedPlan = jibBuild(container = containerSettings(args = listOf("--server.port=9090"))).plan()
        assertEquals(listOf("--server.port=9090"), replacedPlan.cmd)
    }

    // 0008

    @Test
    fun `Jib reports the missing path for each dependency layer`() {
        val app = jar("build/tasks/app/app.jar", mainClass = "app.MainKt")
        for (path in listOf("lib/release.jar", "lib/dev-SNAPSHOT.jar", "build/tasks/shared/shared.jar")) {
            val missing = tmp.resolve(path)
            val build = jibBuild(appJar = app, dependencies = listOf(missing))

            val error = assertFailsWith<NoSuchFileException> { build.plan() }
            assertEquals(missing.toString(), error.file)
        }
    }

    // 0016

    @Test
    fun `jib-classpath-file contains the raw classpath like Jib Gradle`() {
        val plan = jibBuild(application = applicationSettings(extraClasspath = listOf("/extra files"))).plan()

        assertEquals("/extra files:/app/classes", plan.contentOf("/app/jib-classpath-file"))
    }

    @Test
    fun `Java 8 passes spaces directly to the launcher without argument file quoting`() {
        val plan = jibBuild(application = applicationSettings(root = "/my app"), targetJavaVersion = 8).plan()
        assertEquals(listOf("java", "-cp", "/my app/classes", "app.MainKt"), plan.entrypoint)
    }

    @Test
    fun `Java 9+ reads the classpath from the argument file, listing every JAR in order`() {
        val first = jar("lib/first.jar")
        val second = jar("lib/second.jar")
        val plan = jibBuild(dependencies = listOf(first, second), targetJavaVersion = 21).plan()

        assertEquals(listOf("java", "-cp", "@/app/jib-classpath-file", "app.MainKt"), plan.entrypoint)
        assertEquals("/app/classes:/app/libs/first.jar:/app/libs/second.jar", plan.contentOf("/app/jib-classpath-file"))
    }

    @Test
    fun `jvmFlags go before -cp in the default entrypoint`() {
        val plan = jibBuild(application = applicationSettings(jvmFlags = listOf("-Xmx64m"))).plan()

        assertEquals(listOf("java", "-Xmx64m", "-cp", "@/app/jib-classpath-file", "app.MainKt"), plan.entrypoint)
    }
}
