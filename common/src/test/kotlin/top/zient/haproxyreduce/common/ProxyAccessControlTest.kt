package top.zient.haproxyreduce.common

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProxyAccessControlTest {
    private val trusted = InetSocketAddress("192.168.1.42", 25565)
    private val outside = InetSocketAddress("10.168.1.0", 25565)

    @AfterEach fun clear() = ConfigState.clear()

    @Test
    fun `all entry points enforce nonempty allow list in either mode`() {
        for (mode in listOf(Config.WhitelistMode.EMPTY_ALLOW_ALL, Config.WhitelistMode.EMPTY_DENY_ALL)) {
            ProxyAccessControl.load(Config(whitelist = Config.WhitelistConfig(mode, listOf("192.168.1.0/24"))))
            assertTrue(ProxyAccessControl.shouldParse(trusted))
            assertFalse(ProxyAccessControl.shouldParse(outside))
            assertEquals(ProxyAccessControl.shouldParse(trusted), ProxyAccessControl.isAllowed(trusted))
            assertEquals(ProxyAccessControl.shouldParse(outside), ProxyAccessControl.isAllowed(outside))
        }
    }

    @Test
    fun `empty list semantics and blacklist precedence are consistent`() {
        // SOFT_FALLBACK 空名单语义与 EMPTY_DENY_ALL 相同（名单外不信任头）。
        for (mode in Config.WhitelistMode.entries - Config.WhitelistMode.SOFT_FALLBACK) {
            val allowed = mode != Config.WhitelistMode.EMPTY_DENY_ALL
            ProxyAccessControl.load(Config(whitelist = Config.WhitelistConfig(mode, emptyList())))
            assertEquals(allowed, ProxyAccessControl.shouldParse(trusted))
            ProxyAccessControl.load(Config(
                whitelist = Config.WhitelistConfig(mode, emptyList()),
                blacklist = Config.BlacklistConfig(true, listOf("192.168.1.0/24"))
            ))
            assertFalse(ProxyAccessControl.shouldParse(trusted))
        }
        assertFalse(ProxyAccessControl.shouldParse(null))
    }

    @Test
    fun `warning once deduplicates interleaved addresses`() {
        val config = Config(whitelist = Config.WhitelistConfig(ips = emptyList()))
        ProxyAccessControl.load(config)
        assertTrue(ProxyAccessControl.getWarningFor(trusted, config) != null)
        assertTrue(ProxyAccessControl.getWarningFor(outside, config) != null)
        assertEquals(null, ProxyAccessControl.getWarningFor(trusted, config))
    }
}
