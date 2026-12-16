package io.ktor.toolchain.jib

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertTrue

class ReportTest : TempDirTest() {
    @Test
    fun `a tarball result is a path to paste into docker load`() {
        val build = jibBuild(to = targetImage("test/image:1.0.1"))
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
        val build = jibBuild(to = targetImage("test/image:1.0.1"))
        val container = build.containerize(JibTarget.Tar(tmp.resolve("image.tar")))

        val podman = jibBuild(to = targetImage("test/image:1.0.1"), dockerExecutable = "podman")
        val result = podman.describeResult(container, JibTarget.DockerDaemon)
        assertContains(result, "Next       podman run --rm test/image:1.0.1")
        assertContains(build.describeResult(container, JibTarget.DockerDaemon), "Next       docker run --rm test/image:1.0.1")
    }
}
