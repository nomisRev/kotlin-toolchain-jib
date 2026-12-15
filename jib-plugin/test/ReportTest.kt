package io.ktor.toolchain.jib

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The build summary and `jibConfig`/`imageConfig` output (0013): useful, and never a secret. */
class ReportTest : TempDirTest() {

    private fun build() = jibBuild(
        container = JibContainerConfig(environment = mapOf("JWT_SECRET" to "s3cr3t-value"), ports = listOf("8080")),
    ).copy(
        to = JibImage("docker.io/me/app:1.0.1", RegistryCredentials(username = "me", passwordFromHost = "DOCKERHUB_TOKEN")),
        tags = listOf("latest"),
        toOrigin = "tag from settings.publishing.version",
    )

    @Test
    fun `the configuration shows names and sources, never values`() {
        val config = build().describeConfig()

        assertContains(config, "docker.io/me/app:1.0.1 +latest  (tag from settings.publishing.version)")
        assertContains(config, "java -cp @/app/jib-classpath-file app.MainKt")
        assertContains(config, "JWT_SECRET  (names only)")
        assertContains(config, "username 'me', token from host variable \$DOCKERHUB_TOKEN")
        assertContains(config, "Platform   linux/amd64")
        assertFalse("s3cr3t-value" in config)
    }

    @Test
    fun `inspection and tar builds identify invalid resolved references and tags`() {
        val invalid = listOf(
            "from.image" to build().copy(from = JibImage("Invalid Base")),
            "to.image" to build().copy(to = JibImage("ghcr.io/team/app:bad tag")),
            "to.tags[1]" to build().copy(tags = listOf("valid", "bad tag")),
        )
        for ((field, build) in invalid) {
            val preview = assertFailsWith<IllegalArgumentException> { build.describeConfig() }
            val tar = assertFailsWith<IllegalArgumentException> { build.containerize(JibTarget.Tar(tmp.resolve("bad.tar"))) }
            assertContains(preview.message!!, field)
            assertContains(tar.message!!, field)
        }
    }

    @Test
    fun `inspection catches conflicting credentials without resolving them`() {
        val credentials = RegistryCredentials("ci", "PREVIEW_TOKEN", "missing-helper")
        val image = JibImage("ghcr.io/team/app", credentials)
        for (invalid in listOf(build().copy(from = image), build().copy(to = image))) {
            val error = assertFailsWith<IllegalArgumentException> { invalid.describeConfig() }
            assertContains(error.message!!, "not both")
        }
    }

    @Test
    fun `inspection and build summaries warn about numeric IDs for named ownership`() {
        val rules = listOf("demo:staff", "demo:2002", "1001:staff", "demo", "1001", "1001:2002").mapIndexed { index, owner ->
            FileRule("/file$index", ownership = owner)
        }
        val build = build().copy(files = JibFilesConfig(rules = rules))
        for (report in listOf(build.describeConfig(), build.describe(null, JibTarget.Registry))) {
            assertContains(report, "files.rules[0].ownership 'demo:staff' writes numeric IDs 0:0")
            assertContains(report, "files.rules[1].ownership 'demo:2002' writes numeric IDs 0:2002")
            assertContains(report, "files.rules[2].ownership '1001:staff' writes numeric IDs 1001:0")
            assertContains(report, "files.rules[3].ownership 'demo' writes numeric IDs 0:0")
            assertFalse("files.rules[4]" in report)
            assertFalse("files.rules[5]" in report)
        }
    }

    @Test
    fun `multi-platform configuration reports Platforms with multi-platform registry output hint`() {
        val multiBuild = build().copy(
            platforms = listOf(JibPlatform("linux", "amd64"), JibPlatform("linux", "arm64")),
            platformsOrigin = "from JIB_OVERRIDES",
        )
        val config = multiBuild.describeConfig()
        assertContains(config, "Platforms  linux/amd64, linux/arm64 (multi-platform registry output)  (from JIB_OVERRIDES)")
    }

    @Test
    fun `the plan before a local build leaves out push credentials`() {
        val plan = build().describe(listOf("java"), JibTarget.Tar(tmp.resolve("x.tar")))

        assertFalse("Push auth" in plan)
        assertFalse("JWT_SECRET" in plan)
    }

    @Test
    fun `a tarball result is a path to paste into docker load`() {
        val build = build().copy(to = JibImage("test/image:1.0.1"))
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
        val build = build().copy(to = JibImage("test/image:1.0.1"))
        val container = build.containerize(JibTarget.Tar(tmp.resolve("image.tar")))

        val result = build.describeResult(container, JibTarget.DockerDaemon(executable = "podman"))
        assertContains(result, "Next       podman run --rm test/image:1.0.1")
        assertContains(build.describeResult(container, JibTarget.DockerDaemon(), nextStep = "./kotlin do runDocker"), "Next       ./kotlin do runDocker")
    }
}
