package io.ktor.toolchain.jib

import com.google.cloud.tools.jib.api.ImageReference
import com.google.cloud.tools.jib.frontend.CredentialRetrieverFactory
import com.google.cloud.tools.jib.registry.credentials.CredentialHelperNotFoundException
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** Registry credentials (0005). Host variables come through the `getenv` seam, so the real environment is never read. */
class CredentialsTest : TempDirTest() {
    private val image = ImageReference.parse("ghcr.io/owner/app")

    @Test
    fun `username and credHelper together are rejected`() {
        val from = baseImage("scratch", auth = auth("me", "TOKEN"), credHelper = helper("desktop"))
        val error = assertFailsWith<IllegalArgumentException> { jibBuild(from = from).plan() }
        assertContains(error.message!!, "not both")
    }

    @Test
    fun `an unset host variable fails and names it`() {
        val error = assertFailsWith<IllegalStateException> {
            auth("me", "NOT_SET").credential(image) { null }
        }
        assertContains(error.message!!, "Host environment variable 'NOT_SET'")
    }

    @Test
    fun `the password is read from the named host variable`() {
        val known = auth("me", "GHCR_TOKEN").credential(image) { name -> if (name == "GHCR_TOKEN") "secret" else null }

        assertEquals("me", known.username)
        assertEquals("secret", known.password)
    }

    @Test
    fun `a scratch build does not need the configured pull helper installed`() {
        val from = baseImage("scratch", credHelper = helper(tmp.resolve("missing-helper").toString()))
        jibBuild(from = from).containerize(JibTarget.Tar(tmp.resolve("image.tar")))
    }

    @Test
    fun `Jib reports a missing helper only when retrieving credentials`() {
        val path = tmp.resolve("missing-helper").toString()
        val retriever = CredentialRetrieverFactory.forImage(image) {}.dockerCredentialHelper(credHelperExecutable(path))
        val error = assertFailsWith<CredentialHelperNotFoundException> { retriever.retrieve() }
        assertContains(error.message!!, path)
    }

    @Test
    fun `a helper suffix and full name select the same executable`() {
        assertEquals("docker-credential-desktop", credHelperExecutable("desktop"))
        assertEquals("docker-credential-desktop", credHelperExecutable("docker-credential-desktop"))
    }

    @Test
    fun `DOCKER_CONFIG points at its config json`() {
        assertEquals(Path.of("/ci/docker", "config.json"), dockerConfigFile { if (it == "DOCKER_CONFIG") "/ci/docker" else null })
        assertNull(dockerConfigFile { null })
        assertNull(dockerConfigFile { " " })
    }
}
