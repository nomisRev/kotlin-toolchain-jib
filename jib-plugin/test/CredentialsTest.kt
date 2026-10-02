package io.ktor.toolchain.jib

import com.google.cloud.tools.jib.api.ImageReference
import java.nio.file.Path
import kotlin.io.path.setPosixFilePermissions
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
    fun `a missing credential helper fails before any network access`() {
        val error = assertFailsWith<IllegalArgumentException> { credHelperExecutable("does-not-exist-0015", image) }
        assertContains(error.message!!, "Credential helper 'docker-credential-does-not-exist-0015'")
        assertContains(error.message!!, "Remove 'credHelper'")
    }

    @Test
    fun `a credential helper given as a path is used as is when executable`() {
        val helper = tmp.resolve("docker-credential-fake").write("#!/bin/sh\n")
        helper.setPosixFilePermissions(java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x"))

        assertEquals(helper.toString(), credHelperExecutable(helper.toString(), image))
        assertFailsWith<IllegalArgumentException> { credHelperExecutable(tmp.resolve("absent").toString(), image) }
    }

    @Test
    fun `DOCKER_CONFIG points at its config json`() {
        assertEquals(Path.of("/ci/docker", "config.json"), dockerConfigFile { if (it == "DOCKER_CONFIG") "/ci/docker" else null })
        assertNull(dockerConfigFile { null })
        assertNull(dockerConfigFile { " " })
    }
}
