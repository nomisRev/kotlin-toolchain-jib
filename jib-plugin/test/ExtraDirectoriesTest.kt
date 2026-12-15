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
    fun `a symlinked file is copied as its target`() {
        val target = tmp.resolve("target.txt").write("content")
        val dir = tmp.resolve("extra").createDirectories()
        Files.createSymbolicLink(dir.resolve("link.txt"), target)

        val layer = ExtraDirectory(dir).toLayer(time)

        assertEquals("644", layer.mode("/link.txt"))
    }

    @Test
    fun `a missing extra directory fails clearly`() {
        val error = assertFailsWith<IllegalArgumentException> { ExtraDirectory(tmp.resolve("absent")).toLayer(time) }
        assertContains(error.message!!, "does not exist")
    }
}
