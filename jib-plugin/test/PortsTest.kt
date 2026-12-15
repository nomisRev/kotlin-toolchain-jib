package io.ktor.toolchain.jib

import com.google.cloud.tools.jib.api.buildplan.Port
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class PortsTest : TempDirTest() {
    private fun exposed(vararg specs: String) =
        jibBuild(container = JibContainerConfig(ports = specs.toList())).plan().exposedPorts

    private fun rejects(spec: String) {
        val error = assertFailsWith<IllegalArgumentException>(spec) { exposed("443", spec) }
        assertContains(error.message!!, "container.ports[1]")
        assertContains(error.message!!, "'$spec'")
    }

    @Test
    fun `ports expand inclusively and deduplicate by number and protocol`() {
        assertEquals(
            setOf(Port.tcp(1), Port.tcp(65535), Port.tcp(53), Port.udp(53), Port.udp(54), Port.udp(55)),
            exposed("1", "65535/tcp", "53-53", "53-55/UDP", "54/udp"),
        )
    }

    @Test
    fun `descending ranges cannot silently disappear`() = rejects("8080-8070")

    @Test
    fun `ranges cannot have more than two bounds`() = rejects("8000-8001-8002")

    @Test
    fun `unknown or missing protocols cannot silently become TCP`() {
        for (spec in listOf("53/udpp", "53/", "53/udp/tcp")) rejects(spec)
    }

    @Test
    fun `both bounds must be valid port numbers`() {
        for (spec in listOf("0", "65536", "0-2", "65535-65536", "999999999999")) rejects(spec)
    }

    @Test
    fun `malformed ports identify the configuration entry`() {
        for (spec in listOf("", "http", "80-", "-80", "80--81", "8080:80", "+80")) rejects(spec)
    }
}
