package io.ktor.toolchain.jib

import com.google.cloud.tools.jib.api.buildplan.FileEntriesLayer
import com.google.cloud.tools.jib.api.buildplan.FilePermissions
import java.nio.file.Files
import java.time.Instant
import kotlin.io.path.createDirectories
import kotlin.io.path.isDirectory
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Extra directories (0009): every path is an entry, so empty folders and directory permissions survive. */
class ExtraDirectoriesTest : TempDirTest() {
    private val time = Instant.ofEpochSecond(1)

    private fun FileEntriesLayer.paths() = entries.map { it.extractionPath.toString() }
    private fun FileEntriesLayer.mode(path: String) = entries.single { it.extractionPath.toString() == path }.permissions.toOctalString()

    @Test
    fun `an empty folder is an entry with default directory permissions`() {
        val dir = tmp.resolve("extra").also { it.resolve("data").createDirectories() }

        val layer = ExtraDirectory(dir, into = "/app").toLayer(time)

        assertEquals(listOf("/app/data"), layer.paths())
        assertTrue(layer.entries.single().sourceFile.isDirectory())
        assertEquals("755", layer.mode("/app/data"))
        assertEquals(time, layer.entries.single().modificationTime)
    }

    @Test
    fun `files default to 644 and permissions apply to directories too`() {
        val dir = tmp.resolve("extra")
        dir.resolve("data/readme.txt").write("x")

        val build = jibBuild(
            extraDirectories = listOf(ExtraDirectory(dir, into = "/app")),
            files = JibFilesConfig(
                rules = listOf(
                    FileRule(pattern = "/app/data", permissions = FilePermissions.fromOctalString("777")),
                ),
            ),
        )
        val plan = build.plan()

        assertEquals("777", plan.entry("/app/data").permissions.toOctalString())
        assertEquals("644", plan.entry("/app/data/readme.txt").permissions.toOctalString())
    }

    @Test
    fun `the first matching rule wins, an exact path has no priority over an earlier glob`() {
        val dir = tmp.resolve("extra")
        dir.resolve("bin/run.sh").write("#!/bin/sh")
        dir.resolve("conf/app.conf").write("x")

        val build = jibBuild(
            extraDirectories = listOf(ExtraDirectory(dir, into = "/app")),
            files = JibFilesConfig(
                rules = listOf(
                    FileRule(pattern = "/app/bin/*", permissions = FilePermissions.fromOctalString("750")),
                    FileRule(pattern = "/app/bin/*.sh", permissions = FilePermissions.fromOctalString("755")),
                    FileRule(pattern = "/app/conf/**", permissions = FilePermissions.fromOctalString("600")),
                    FileRule(pattern = "/app/conf/app.conf", permissions = FilePermissions.fromOctalString("640")),
                ),
            ),
        )
        val plan = build.plan()

        assertEquals("750", plan.entry("/app/bin/run.sh").permissions.toOctalString())
        assertEquals("600", plan.entry("/app/conf/app.conf").permissions.toOctalString())
    }

    @Test
    fun `includes and excludes test each path on its own`() {
        val dir = tmp.resolve("extra")
        dir.resolve("a.sh").write("a")
        dir.resolve("b.txt").write("b")
        dir.resolve("cache/tmp.bin").write("c")
        dir.resolve("empty").createDirectories()

        val included = ExtraDirectory(dir, includes = listOf("*.sh")).toLayer(time)
        val excluded = ExtraDirectory(dir, excludes = listOf("cache/**")).toLayer(time)

        assertEquals(listOf("/a.sh"), included.paths())
        assertEquals(listOf("/a.sh", "/b.txt", "/cache", "/empty"), excluded.paths())
    }

    @Test
    fun `a symlinked directory becomes an empty directory entry, like Jib`() {
        val real = tmp.resolve("real").also { it.resolve("inside.txt").write("x") }
        val dir = tmp.resolve("extra").createDirectories()
        Files.createSymbolicLink(dir.resolve("linked"), real)

        val layer = ExtraDirectory(dir, into = "/app").toLayer(time)

        // The link itself is an entry; its contents are not walked.
        assertEquals(listOf("/app/linked"), layer.paths())
        assertEquals("755", layer.mode("/app/linked"))
    }

    @Test
    fun `an internal file link copies the target under the link name`() {
        val dir = tmp.resolve("extra").createDirectories()
        val target = dir.resolve("target.txt").write("content")
        Files.createSymbolicLink(dir.resolve("link.txt"), target.fileName)
        val build = jibBuild(extraDirectories = listOf(ExtraDirectory(dir, includes = listOf("link.txt"))))
        val tar = tmp.resolve("image.tar")
        build.containerize(JibTarget.Tar(tar))

        val entry = ImageTar.read(tar).layerEntries.getValue("/link.txt")
        assertEquals("content", entry.content.decodeToString())
        assertEquals("644", entry.mode.toString(8))
    }

    @Test
    fun `selected file links must stay inside the source even through another link`() {
        val dir = tmp.resolve("extra").createDirectories()
        val outside = tmp.resolve("extra-backup/data.txt").write("outside")
        val direct = Files.createSymbolicLink(dir.resolve("direct"), dir.relativize(outside))
        Files.createSymbolicLink(dir.resolve("chain"), direct.fileName)

        for (name in listOf("direct", "chain")) {
            val error = assertFailsWith<IllegalArgumentException> {
                ExtraDirectory(dir, includes = listOf(name)).toLayer(time)
            }
            assertContains(error.message!!, name)
            assertContains(error.message!!, "outside")
        }
        assertTrue(ExtraDirectory(dir, excludes = listOf("*")).toLayer(time).entries.isEmpty())
    }

    @Test
    fun `index tracks the link without hashing an external file`() {
        val dir = tmp.resolve("jib").createDirectories()
        val outside = tmp.resolve("data.txt").write("one")
        val link = Files.createSymbolicLink(dir.resolve("link"), outside)
        val before = Files.readString(directoryIndex())
        outside.write("two")
        assertEquals(before, Files.readString(directoryIndex()))

        Files.delete(link)
        Files.createSymbolicLink(link, tmp.resolve("other.txt").write("two"))
        assertTrue(before != Files.readString(directoryIndex()))
    }

    @Test
    fun `a missing extra directory fails clearly`() {
        val error = assertFailsWith<IllegalArgumentException> { ExtraDirectory(tmp.resolve("absent")).toLayer(time) }
        assertContains(error.message!!, "does not exist")
    }
}
