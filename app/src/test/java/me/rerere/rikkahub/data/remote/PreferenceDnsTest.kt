package me.rerere.rikkahub.data.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Inet6Address
import java.net.InetAddress

class PreferenceDnsTest {
    private fun address(host: String): InetAddress = InetAddress.getByName(host)

    private val ipv4 = listOf(address("1.1.1.1"), address("8.8.8.8"))
    private val ipv6 = listOf(address("2606:4700::1111"), address("2606:4700::8888"))

    @Test
    fun keepsOriginalAddressesWhenDisabled() {
        val mixed = ipv4 + ipv6
        val result = decideAddresses(addresses = mixed, alwaysIpv4 = false)
        assertSame(mixed, result)
    }

    @Test
    fun dropsEveryIpv6WhenEnabled() {
        val mixed = ipv4 + ipv6
        val result = decideAddresses(addresses = mixed, alwaysIpv4 = true)

        assertEquals(ipv4, result)
        assertTrue(result.none { it is Inet6Address })
    }

    @Test
    fun keepsIpv4OrderWhenEnabled() {
        val mixed = listOf(address("8.8.8.8"), address("2606:4700::1111"), address("1.1.1.1"))
        val result = decideAddresses(addresses = mixed, alwaysIpv4 = true)

        assertEquals(listOf(address("8.8.8.8"), address("1.1.1.1")), result)
    }

    @Test
    fun fallsBackToOriginalForIpv6OnlyHost() {
        // 返回空列表会让 OkHttp 直接抛 UnknownHostException，比连不上更糟
        val result = decideAddresses(addresses = ipv6, alwaysIpv4 = true)
        assertSame(ipv6, result)
    }

    @Test
    fun leavesIpv4OnlyResultUntouchedWhenEnabled() {
        val result = decideAddresses(addresses = ipv4, alwaysIpv4 = true)
        assertEquals(ipv4, result)
    }
}
