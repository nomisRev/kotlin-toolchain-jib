package io.ktor.toolchain.jib

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Main class (0006), placement-based classpath and argument files (0007), missing entries (0008), Java 9+ argfile (0016). */
class EntrypointTest : TempDirTest() {

    // 0006

    @Test
    fun `custom entrypoint works with a JAR without Main-Class`() {
        val plan = jibBuild(
            appJar = jar("module/lib.jar"),
            container = JibContainerConfig(entrypoint = listOf("/bin/sh", "-c", "echo ok")),
        ).plan()

        assertEquals(listOf("/bin/sh", "-c", "echo ok"), plan.entrypoint)
        assertNull(plan.entryOrNull("/app/jib-main-class-file"))
        plan.entry("/app/jib-classpath-file")
    }

    @Test
    fun `default entrypoint without any main class fails with the Toolchain options`() {
        val error = assertFailsWith<IllegalArgumentException> { jibBuild(appJar = jar("module/lib.jar")).plan() }

        assertContains(error.message!!, "No main class in lib.jar")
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
    fun `container mainClass overrides the manifest`() {
        val plan = jibBuild(container = JibContainerConfig(mainClass = "other.Main")).plan()

        assertEquals("other.Main", plan.entrypoint!!.last())
        assertEquals("other.Main", plan.contentOf("/app/jib-main-class-file"))
    }

    @Test
    fun `mainClassOf is null for a JAR without Main-Class`() {
        assertNull(mainClassOf(jar("lib.jar")))
        assertEquals("app.MainKt", mainClassOf(jar("app.jar", mainClass = "app.MainKt")))
    }

    // 0007

    @Test
    fun `expanded classpath follows Jib's renaming when JAR names collide, in classpath order`() {
        val a = jar("a/common-1.0.jar", entries = mapOf("a/A.class" to ByteArray(3)))
        val b = jar("b/common-1.0.jar", entries = mapOf("b/B.class" to ByteArray(40)))
        val plan = jibBuild(
            dependencies = listOf(a, b),
            targetJavaVersion = 8,
            container = JibContainerConfig(expandClasspathDependencies = true),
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
    fun `custom entrypoint only warns about jvmFlags and still fills the argument files`() {
        val plan = jibBuild(
            container = JibContainerConfig(
                entrypoint = listOf("sh"),
                jvmFlags = listOf("-Xmx64m"),
                mainClass = "custom.Main",
                extraClasspath = listOf("/extra"),
            ),
        ).plan()

        assertEquals("custom.Main", plan.contentOf("/app/jib-main-class-file"))
        assertTrue(plan.contentOf("/app/jib-classpath-file").startsWith("/extra:"))
    }

    // 0008

    @Test
    fun `a missing runtime classpath entry fails and names the path`() {
        val missing = tmp.resolve("nope/missing.jar")
        val error = assertFailsWith<IllegalArgumentException> { jibBuild(dependencies = listOf(missing)).plan() }

        assertContains(error.message!!, missing.toString())
        assertContains(error.message!!, "fail at runtime")
    }

    // 0016

    @Test
    fun `Java 9+ reads the classpath from the argument file, listing every JAR in order`() {
        val first = jar("lib/first.jar")
        val second = jar("lib/second.jar")
        val plan = jibBuild(dependencies = listOf(first, second), targetJavaVersion = 21).plan()

        assertEquals(listOf("java", "-cp", "@/app/jib-classpath-file", "app.MainKt"), plan.entrypoint)
        assertEquals("/app/classes:/app/libs/first.jar:/app/libs/second.jar", plan.contentOf("/app/jib-classpath-file"))
    }

    @Test
    fun `Java 8 keeps the libs wildcard unless expansion is on`() {
        val plan = jibBuild(dependencies = listOf(jar("lib/dep.jar")), targetJavaVersion = 8).plan()

        assertEquals(listOf("java", "-cp", "/app/classes:/app/libs/*", "app.MainKt"), plan.entrypoint)
    }

    @Test
    fun `jvmFlags go before -cp in the default entrypoint`() {
        val plan = jibBuild(container = JibContainerConfig(jvmFlags = listOf("-Xmx64m"))).plan()

        assertEquals(listOf("java", "-Xmx64m", "-cp", "@/app/jib-classpath-file", "app.MainKt"), plan.entrypoint)
    }
}
