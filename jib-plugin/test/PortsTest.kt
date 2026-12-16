package io.ktor.toolchain.jib

import com.google.cloud.tools.jib.api.buildplan.Port
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class PortsTest : TempDirTest() {
    private fun exposed(vararg specs: String) =
        jibBuild(container = JibContainerConfig(ports = specs.toList())).plan().exposedPorts

    @Test
    fun `ports expand inclusively and deduplicate by number and protocol`() {
        assertEquals(
            setOf(Port.tcp(1), Port.tcp(65535), Port.tcp(53), Port.udp(53), Port.udp(54), Port.udp(55)),
            exposed("1", "65535/tcp", "53-53", "53-55/udp", "54/udp"),
        )
    }

    @Test
    fun `port specifications reach Jib without normalization`() {
        for (spec in listOf("53/UDP", " 80 ", "80 - 81/tcp", "80/sctp", "8080-8070", "0", "65536")) {
            assertFailsWith<NumberFormatException>(spec) { exposed("443", spec) }
        }
    }
}
