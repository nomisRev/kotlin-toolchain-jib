package io.ktor.toolchain.jib

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ReportTest : TempDirTest() {
    @Test
    fun `a local tar build ignores unused push credentials`() {
        val credentials = RegistryCredentials("ci", "MISSING_PUSH_TOKEN", "missing-helper")
        val build = jibBuild().copy(to = JibImage("ghcr.io/team/app:ci", credentials))
        val tar = tmp.resolve("local.tar")
        build.containerize(JibTarget.Tar(tar))
        assertContains(ImageTar.read(tar).manifest, "ghcr.io/team/app:ci")
    }

    @Test
    fun `Jib validates additional tags at build time`() {
        val build = jibBuild().copy(tags = listOf("bad tag"))
        assertFailsWith<IllegalArgumentException> { build.containerize(JibTarget.Tar(tmp.resolve("bad.tar"))) }
    }

    @Test
    fun `warn about numeric IDs for named ownership`() {
        val rules = listOf("demo:staff", "demo:2002", "1001:staff", "demo", "1001", "1001:2002").mapIndexed { index, owner ->
            FileRule("/file$index", ownership = owner)
        }
        val warnings = JibFilesConfig(rules = rules).ownershipWarnings()
        assertContains(warnings[0], "files.rules[0].ownership 'demo:staff' writes numeric IDs 0:0")
        assertContains(warnings[1], "files.rules[1].ownership 'demo:2002' writes numeric IDs 0:2002")
        assertContains(warnings[2], "files.rules[2].ownership '1001:staff' writes numeric IDs 1001:0")
        assertContains(warnings[3], "files.rules[3].ownership 'demo' writes numeric IDs 0:0")
        assertEquals(4, warnings.size)
    }

    @Test
    fun `a tarball result is a path to paste into docker load`() {
        val build = jibBuild().copy(to = JibImage("test/image:1.0.1"))
        val tar = tmp.resolve("out/image.tar")
        val container = build.containerize(JibTarget.Tar(tar))

        val result = build.describeResult(container, JibTarget.Tar(tar), workingDir = tmp)
        assertContains(result, "Tarball    out/image.tar")
        assertContains(result, "Next       docker load -i 'out/image.tar'")
        assertContains(result, "Digest     sha256:")

        val elsewhere = build.describeResult(container, JibTarget.Tar(tar), workingDir = tmp.resolve("other"))
        assertTrue(tar.toAbsolutePath().toString() in elsewhere)
    }

    @Test
    fun `a daemon result suggests running the image with the configured client`() {
        val build = jibBuild().copy(to = JibImage("test/image:1.0.1"))
        val container = build.containerize(JibTarget.Tar(tmp.resolve("image.tar")))

        val result = build.describeResult(container, JibTarget.DockerDaemon(executable = "podman"))
        assertContains(result, "Next       podman run --rm test/image:1.0.1")
        assertContains(build.describeResult(container, JibTarget.DockerDaemon()), "Next       docker run --rm test/image:1.0.1")
    }
}
