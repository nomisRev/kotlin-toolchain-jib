package io.ktor.toolchain.jib

import com.google.cloud.tools.jib.api.ImageReference
import com.google.cloud.tools.jib.frontend.CredentialRetrieverFactory
import com.google.cloud.tools.jib.registry.credentials.CredentialHelperNotFoundException
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull

/** Registry credentials (0005). Host variables come through the `getenv` seam, so the real environment is never read. */
class CredentialsTest : TempDirTest() {
    private val image = ImageReference.parse("ghcr.io/owner/app")

    @Test
    fun `username without passwordFromHost is rejected`() {
        val error = assertFailsWith<IllegalArgumentException> { RegistryCredentials(username = "me").resolve(image) { null } }
        assertContains(error.message!!, "Incomplete credentials for ghcr.io/owner/app")
    }

    @Test
    fun `passwordFromHost without username is rejected`() {
        val error = assertFailsWith<IllegalArgumentException> { RegistryCredentials(passwordFromHost = "TOKEN").resolve(image) { null } }
        assertContains(error.message!!, "Incomplete credentials")
    }

    @Test
    fun `username and credHelper together are rejected`() {
        val error = assertFailsWith<IllegalArgumentException> {
            RegistryCredentials(username = "me", passwordFromHost = "TOKEN", credHelper = "desktop").resolve(image) { "x" }
        }
        assertContains(error.message!!, "not both")
    }

    @Test
    fun `an unset host variable fails and names it`() {
        val error = assertFailsWith<IllegalStateException> {
            RegistryCredentials(username = "me", passwordFromHost = "NOT_SET").resolve(image) { null }
        }
        assertContains(error.message!!, "Host environment variable 'NOT_SET'")
    }

    @Test
    fun `the password is read from the named host variable`() {
        val explicit = RegistryCredentials(username = "me", passwordFromHost = "GHCR_TOKEN")
            .resolve(image) { name -> if (name == "GHCR_TOKEN") "secret" else null }

        val known = assertIs<ExplicitCredential.Known>(explicit)
        assertEquals("me", known.credential.username)
        assertEquals("secret", known.credential.password)
    }

    @Test
    fun `no settings means Docker's own configuration`() {
        assertNull(RegistryCredentials().resolve(image) { null })
    }

    @Test
    fun `a scratch build does not need the configured pull helper installed`() {
        val credentials = RegistryCredentials(credHelper = tmp.resolve("missing-helper").toString())
        val build = jibBuild().copy(from = JibImage("scratch", credentials))

        build.containerize(JibTarget.Tar(tmp.resolve("image.tar")))
    }

    @Test
    fun `Jib reports a missing helper only when retrieving credentials`() {
        val path = tmp.resolve("missing-helper").toString()
        val helper = assertIs<ExplicitCredential.Helper>(RegistryCredentials(credHelper = path).resolve(image))
        assertEquals(path, helper.executable)
        val retriever = CredentialRetrieverFactory.forImage(image) {}.dockerCredentialHelper(helper.executable)

        val error = assertFailsWith<CredentialHelperNotFoundException> { retriever.retrieve() }
        assertContains(error.message!!, path)
    }

    @Test
    fun `a helper suffix and full name select the same executable`() {
        val expected = ExplicitCredential.Helper("docker-credential-desktop")
        assertEquals(expected, RegistryCredentials(credHelper = "desktop").resolve(image))
        assertEquals(expected, RegistryCredentials(credHelper = "docker-credential-desktop").resolve(image))
    }

    @Test
    fun `DOCKER_CONFIG points at its config json`() {
        assertEquals(Path.of("/ci/docker", "config.json"), dockerConfigFile { if (it == "DOCKER_CONFIG") "/ci/docker" else null })
        assertNull(dockerConfigFile { null })
        assertNull(dockerConfigFile { " " })
    }
}
