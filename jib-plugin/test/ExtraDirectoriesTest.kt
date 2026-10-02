package io.ktor.toolchain.jib

import com.google.cloud.tools.jib.api.buildplan.FileEntriesLayer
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

        val layer = ExtraDirectory(dir, into = "/app").toLayer(emptyMap(), time)

        assertEquals(listOf("/app/data"), layer.paths())
        assertTrue(layer.entries.single().sourceFile.isDirectory())
        assertEquals("755", layer.mode("/app/data"))
        assertEquals(time, layer.entries.single().modificationTime)
    }

    @Test
    fun `files default to 644 and permissions apply to directories too`() {
        val dir = tmp.resolve("extra")
        dir.resolve("data/readme.txt").write("x")

        val layer = ExtraDirectory(dir, into = "/app").toLayer(mapOf("/app/data" to "777"), time)

        assertEquals("777", layer.mode("/app/data"))
        assertEquals("644", layer.mode("/app/data/readme.txt"))
    }

    @Test
    fun `an exact path wins over globs, then the first matching glob wins`() {
        val dir = tmp.resolve("extra")
        dir.resolve("bin/run.sh").write("#!/bin/sh")
        dir.resolve("conf/app.conf").write("x")

        val layer = ExtraDirectory(dir, into = "/app").toLayer(
            linkedMapOf("/app/bin/*" to "750", "/app/bin/*.sh" to "755", "/app/conf/**" to "600", "/app/conf/app.conf" to "640"),
            time,
        )

        assertEquals("750", layer.mode("/app/bin/run.sh"))
        assertEquals("640", layer.mode("/app/conf/app.conf"))
    }

    @Test
    fun `includes and excludes test each path on its own`() {
        val dir = tmp.resolve("extra")
        dir.resolve("a.sh").write("a")
        dir.resolve("b.txt").write("b")
        dir.resolve("cache/tmp.bin").write("c")
        dir.resolve("empty").createDirectories()

        val included = ExtraDirectory(dir, includes = listOf("*.sh")).toLayer(emptyMap(), time)
        val excluded = ExtraDirectory(dir, excludes = listOf("cache/**")).toLayer(emptyMap(), time)

        assertEquals(listOf("/a.sh"), included.paths())
        assertEquals(listOf("/a.sh", "/b.txt", "/cache", "/empty"), excluded.paths())
    }

    @Test
    fun `a symlinked directory becomes an empty directory entry, like Jib`() {
        val real = tmp.resolve("real").also { it.resolve("inside.txt").write("x") }
        val dir = tmp.resolve("extra").createDirectories()
        Files.createSymbolicLink(dir.resolve("linked"), real)

        val layer = ExtraDirectory(dir, into = "/app").toLayer(emptyMap(), time)

        // The link itself is an entry; its contents are not walked.
        assertEquals(listOf("/app/linked"), layer.paths())
        assertEquals("755", layer.mode("/app/linked"))
    }

    @Test
    fun `a symlinked file is copied as its target`() {
        val target = tmp.resolve("target.txt").write("content")
        val dir = tmp.resolve("extra").createDirectories()
        Files.createSymbolicLink(dir.resolve("link.txt"), target)

        val layer = ExtraDirectory(dir).toLayer(emptyMap(), time)

        assertEquals("644", layer.mode("/link.txt"))
    }

    @Test
    fun `a missing extra directory fails clearly`() {
        val error = assertFailsWith<IllegalArgumentException> { ExtraDirectory(tmp.resolve("absent")).toLayer(emptyMap(), time) }
        assertContains(error.message!!, "does not exist")
    }
}
