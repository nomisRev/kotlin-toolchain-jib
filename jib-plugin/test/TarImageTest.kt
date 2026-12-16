package io.ktor.toolchain.jib

import com.google.cloud.tools.jib.api.buildplan.FilePermissions
import java.nio.file.Files
import java.util.concurrent.ExecutionException
import kotlin.io.path.createDirectories
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * End to end, still offline: a real image tarball built onto `scratch`, read back with [ImageTar].
 * Guards what the build plan alone can't show: Jib's renamed files, directory entries and modes in the actual layers.
 */
class TarImageTest : TempDirTest() {

    @Test
    fun `extra directories can contribute files to the same image directory`() {
        val first = tmp.resolve("first").also { it.resolve("etc/a").write("one") }
        val second = tmp.resolve("second").also { it.resolve("etc/b").write("two") }
        val build = jibBuild(extraDirectories = listOf(ExtraDirectory(first), ExtraDirectory(second)))
        val tar = tmp.resolve("image.tar")

        build.containerize(JibTarget.Tar(tar))

        val entries = ImageTar.read(tar).layerEntries
        assertEquals("one", entries.getValue("/etc/a").content.decodeToString())
        assertEquals("two", entries.getValue("/etc/b").content.decodeToString())
    }

    @Test
    fun `colliding JARs, argument files and extra directories land in the tar as planned`() {
        val a = jar("a/common-1.0.jar", entries = mapOf("a/A.class" to ByteArray(3)))
        val b = jar("b/common-1.0.jar", entries = mapOf("b/B.class" to ByteArray(40)))
        val extra = tmp.resolve("extra").also {
            it.resolve("data").createDirectories()
            Files.createSymbolicLink(it.resolve("linked"), tmp.resolve("module").createDirectories())
        }
        val build = jibBuild(
            dependencies = listOf(a, b),
            extraDirectories = listOf(ExtraDirectory(extra, into = "/srv")),
            extraPermissions = mapOf(
                "/srv/data" to FilePermissions.fromOctalString("777"),
                "/app/**" to FilePermissions.fromOctalString("600"),
            ),
        )

        val tar = tmp.resolve("image.tar")
        build.containerize(JibTarget.Tar(tar))
        val image = ImageTar.read(tar)

        assertContains(image.config, "\"Entrypoint\":[\"java\",\"-cp\",\"@/app/jib-classpath-file\",\"app.MainKt\"]")
        val classpath = image.layerEntries.getValue("/app/jib-classpath-file").content.decodeToString().split(":")
        val libs = classpath.filter { it.startsWith("/app/libs/") }
        assertEquals(2, libs.toSet().size)
        libs.forEach { assertTrue(it in image.layerEntries, "$it is on the classpath but not in the image") }

        val data = image.layerEntries.getValue("/srv/data")
        assertTrue(data.isDirectory)
        assertEquals("777", data.mode.toString(8))
        assertTrue(image.layerEntries.getValue("/srv/linked").isDirectory)
        val argumentFile = image.layerEntries.getValue("/app/jib-classpath-file")
        assertEquals("644", argumentFile.mode.toString(8))
        assertEquals(1L, argumentFile.mtime)
    }

    @Test
    fun `the same inputs produce the same image`() {
        val dependency = jar("lib/dep.jar", entries = mapOf("d/D.class" to ByteArray(5)))
        val first = tmp.resolve("first.tar").also { jibBuild(dependencies = listOf(dependency)).containerize(JibTarget.Tar(it)) }
        val second = tmp.resolve("second.tar").also { jibBuild(dependencies = listOf(dependency)).containerize(JibTarget.Tar(it)) }

        assertEquals(Files.readString(tmp.resolve("work/jib-image.digest")).length, 71) // sha256:<64 hex>
        assertTrue(Files.mismatch(first, second) == -1L, "two builds from the same inputs differ")
    }

    @Test
    fun `Jib rejects multiple platforms for a local tar image`() {
        val build = jibBuild().copy(platforms = listOf(JibPlatform("linux", "amd64"), JibPlatform("linux", "arm64")))

        val error = assertFailsWith<ExecutionException> {
            build.containerize(JibTarget.Tar(tmp.resolve("multi.tar")))
        }
        assertContains(error.cause!!.message!!, "multi-platform image building not supported")
    }

    @Test
    fun `cross-architecture tarball builds successfully and records configured architecture`() {
        val build = jibBuild().copy(
            platforms = listOf(JibPlatform("linux", "arm64")),
        )
        val tar = tmp.resolve("arm64-image.tar")
        build.containerize(JibTarget.Tar(tar))
        val image = ImageTar.read(tar)

        assertContains(image.config, "\"architecture\":\"arm64\"")
        assertContains(image.config, "\"os\":\"linux\"")
    }
}
