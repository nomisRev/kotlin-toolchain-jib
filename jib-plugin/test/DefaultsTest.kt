package io.ktor.toolchain.jib

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Image naming (0012): module name, module version as tag, an explicit push target. */
class DefaultsTest {

    @Test
    fun `module names become valid repository names`() {
        assertEquals("auth-demo", repositoryNameOf("auth-demo"))
        assertEquals("my-app", repositoryNameOf("My App"))
        assertEquals("api_v2", repositoryNameOf("_API_v2."))
        assertEquals("my-app", repositoryNameOf("my..app"))
        assertEquals("a-b", repositoryNameOf("a.-b"))
        assertEquals("a__b--c", repositoryNameOf("a__b--c"))
        assertFailsWith<IllegalArgumentException> { repositoryNameOf("!!!") }
    }

    @Test
    fun `an unset image is the module name, tagged with the version or latest`() {
        assertEquals("auth-demo:1.0.1", targetReference(null, "auth-demo", "1.0.1"))
        assertEquals("auth-demo:latest", targetReference(null, "auth-demo", null))
        assertEquals("auth-demo:latest", targetReference(null, "auth-demo", " "))
    }

    @Test
    fun `an untagged image gets the version, a tag is kept`() {
        assertEquals("docker.io/me/app:1.0.1", targetReference("docker.io/me/app", "auth-demo", "1.0.1"))
        assertEquals("docker.io/me/app:rc1", targetReference("docker.io/me/app:rc1", "auth-demo", "1.0.1"))
    }

    @Test
    fun `a target digest is rejected, it is only known after the build`() {
        val error = assertFailsWith<IllegalArgumentException> { targetReference("docker.io/me/app@sha256:abc", "auth-demo", "1.0.1") }
        assertContains(error.message!!, "docker.io/me/app:1.0.0")
    }

    @Test
    fun `a registry port is not a tag`() {
        assertEquals("localhost:5000/app:1.0.1", targetReference("localhost:5000/app", "auth-demo", "1.0.1"))
        assertEquals("localhost:5000/app:latest", targetReference("localhost:5000/app", "auth-demo", null))
    }

    @Test
    fun `a version that is not a valid tag is rejected with a hint`() {
        val error = assertFailsWith<IllegalArgumentException> { targetReference("docker.io/me/app", "auth-demo", "1.0.1+build.5") }
        assertContains(error.message!!, "settings.publishing.version")
        assertContains(error.message!!, "docker.io/me/app:1.0.0")
    }

    @Test
    fun `the origin note says where the name and tag came from`() {
        assertEquals("name from the module, tag from settings.publishing.version", targetOrigin(null, "1.0.1"))
        assertEquals("latest: no settings.publishing.version", targetOrigin("docker.io/me/app", null))
        assertEquals(null, targetOrigin("docker.io/me/app:rc1", "1.0.1"))
    }

    @Test
    fun `image tasks of a module share one layer cache next to their output directories`() {
        val buildTasks = java.nio.file.Path.of("build/tasks")
        assertEquals(buildTasks.resolve("_auth-demo_jib-cache"), moduleCacheDir(buildTasks.resolve("_auth-demo_buildImage@ktor-plugin"), "auth-demo"))
    }

    @Test
    fun `pushing without a target fails with an example`() {
        val error = assertFailsWith<IllegalArgumentException> { requirePushTarget(null, "Auth Demo", "docker.to.image") }
        assertContains(error.message!!, "'docker.to.image'")
        assertContains(error.message!!, "docker.io/<user>/auth-demo")
        assertEquals("ghcr.io/me/app", requirePushTarget("ghcr.io/me/app", "auth-demo", "to.image"))
    }
}
