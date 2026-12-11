package top.zient.haproxyreduce.common

import org.junit.jupiter.api.Test
import java.net.InetAddress
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class CIDRTest {
    @Test
    fun `IPv4 uses network bits rather than host bits`() {
        val subnet = CIDR.parse("192.168.1.0/24").single()
        assertTrue(subnet.contains("192.168.1.42"))
        assertTrue(subnet.contains("192.168.1.255"))
        assertFalse(subnet.contains("10.168.1.0"))
        assertFalse(subnet.contains("192.168.2.0"))
    }

    @Test
    fun `IPv6 hexadecimal addresses and prefix boundaries are supported`() {
        val subnet = CIDR.parse("2001:db8:abcd::/48").single()
        assertTrue(subnet.contains("2001:db8:abcd:ffff::42"))
        assertFalse(subnet.contains("2001:db8:abce::"))
        assertTrue(CIDR.parse("0.0.0.0/0").single().contains("203.0.113.7"))
        assertFalse(CIDR.parse("0.0.0.0/0").single().contains("::1"))
        assertTrue(CIDR.parse("::/0").single().contains("2001:db8::42"))
        assertTrue(CIDR.parse("::1/128").single().contains("::1"))
        assertFalse(CIDR.parse("::1/128").single().contains("::2"))
        assertTrue(CIDR.parse("192.0.2.1/32").single().contains("192.0.2.1"))
        assertFalse(CIDR.parse("192.0.2.1/32").single().contains("192.0.2.2"))
    }

    @Test
    fun `non byte aligned prefixes compare correctly`() {
        val subnet = CIDR.parse("172.16.0.0/12").single()
        for (second in 0..255) {
            val address = InetAddress.getByAddress(byteArrayOf(172.toByte(), second.toByte(), 123, 45))
            kotlin.test.assertEquals(second in 16..31, subnet.contains(address))
        }
    }

    @Test
    fun `invalid prefixes and hostname CIDR are rejected`() {
        for (value in listOf("192.0.2.1/33", "::1/129", "192.0.2.1/-1", "example.com/24", "300.0.0.1/24")) {
            assertFailsWith<IllegalArgumentException>(value) { CIDR.parse(value) }
        }
    }
}
