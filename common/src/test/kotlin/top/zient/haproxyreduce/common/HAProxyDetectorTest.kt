package top.zient.haproxyreduce.common

import io.netty.buffer.ByteBuf
import io.netty.buffer.Unpooled
import io.netty.channel.ChannelHandler
import io.netty.channel.embedded.EmbeddedChannel
import io.netty.handler.codec.haproxy.HAProxyCommand
import io.netty.handler.codec.haproxy.HAProxyMessage
import io.netty.handler.codec.haproxy.HAProxyMessageEncoder
import io.netty.handler.codec.haproxy.HAProxyProtocolVersion
import io.netty.handler.codec.haproxy.HAProxyProxiedProtocol
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import java.net.InetSocketAddress
import java.net.SocketAddress
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HAProxyDetectorTest {
    private val logger = LoggerFactory.getLogger(javaClass)
    private val config = Config()

    private class ClientChannel(handler: ChannelHandler, private val ip: String) : EmbeddedChannel(handler) {
        override fun remoteAddress0(): SocketAddress = InetSocketAddress(ip, 40000)
    }

    @AfterEach fun clear() = ConfigState.clear()

    @Test
    fun `short direct packet is forwarded immediately including from blacklisted IP`() {
        ProxyAccessControl.load(config.copy(blacklist = Config.BlacklistConfig(true, listOf("192.0.2.0/24"))))
        val channel = ClientChannel(HAProxyDetector(logger, { config }), "192.0.2.42")
        try {
            assertTrue(channel.writeInbound(Unpooled.wrappedBuffer(byteArrayOf(1, 0))))
            val packet = channel.readInbound<ByteBuf>()
            try { assertEquals(2, packet.readableBytes()) } finally { packet.release() }
            assertTrue(channel.isOpen)
        } finally { channel.finishAndReleaseAll() }
    }

    @Test
    fun `both protocol versions decode fragmented headers and preserve following payload`() {
        ProxyAccessControl.load(config)
        for (version in HAProxyProtocolVersion.values()) {
            val message = HAProxyMessage(version, HAProxyCommand.PROXY, HAProxyProxiedProtocol.TCP4,
                "192.0.2.42", "127.0.0.1", 12345, 25565)
            val encoder = EmbeddedChannel(HAProxyMessageEncoder.INSTANCE)
            encoder.writeOutbound(message)
            val bytes = encoder.readOutbound<ByteBuf>()
            val channel = ClientChannel(HAProxyDetector(logger, { config }), "127.0.0.1")
            try {
                while (bytes.isReadable && channel.isOpen) channel.writeInbound(bytes.readRetainedSlice(1))
                val decoded = channel.readInbound<HAProxyMessage>()
                try {
                    assertEquals("192.0.2.42", decoded.sourceAddress())
                    assertEquals(version, decoded.protocolVersion())
                } finally { decoded.release() }
                assertTrue(channel.writeInbound(Unpooled.wrappedBuffer(byteArrayOf(1, 0))))
                channel.readInbound<ByteBuf>().release()
            } finally {
                bytes.release()
                encoder.finishAndReleaseAll()
                channel.finishAndReleaseAll()
            }
        }
    }

    @Test
    fun `coalesced header and payload are forwarded in order`() {
        ProxyAccessControl.load(config)
        val channel = ClientChannel(HAProxyDetector(logger, { config }), "127.0.0.1")
        try {
            val header = "PROXY TCP4 192.0.2.42 127.0.0.1 12345 25565\r\n".toByteArray(Charsets.US_ASCII)
            assertTrue(channel.writeInbound(Unpooled.wrappedBuffer(header + byteArrayOf(1, 0))))
            channel.readInbound<HAProxyMessage>().release()
            val payload = channel.readInbound<ByteBuf>()
            try { assertEquals(2, payload.readableBytes()) } finally { payload.release() }
        } finally { channel.finishAndReleaseAll() }
    }

    @Test
    fun `untrusted proxy header closes connection without forwarding bytes`() {
        ProxyAccessControl.load(config)
        val channel = ClientChannel(HAProxyDetector(logger, { config }), "192.0.2.42")
        try {
            channel.writeInbound(Unpooled.copiedBuffer("PROXY TCP4 192.0.2.1 127.0.0.1 1 25565\r\n", Charsets.US_ASCII))
            assertFalse(channel.isOpen)
            assertNull(channel.readInbound<Any>())
        } finally { channel.finishAndReleaseAll() }
    }

    @Test
    fun `soft fallback downgrades untrusted proxy header to direct connection`() {
        val soft = config.copy(whitelist = config.whitelist.copy(mode = Config.WhitelistMode.SOFT_FALLBACK))
        ProxyAccessControl.load(soft)
        val channel = ClientChannel(HAProxyDetector(logger, { soft }), "192.0.2.42")
        try {
            val header = "PROXY TCP4 192.0.2.1 127.0.0.1 1 25565\r\n".toByteArray(Charsets.US_ASCII)
            assertTrue(channel.writeInbound(Unpooled.wrappedBuffer(header + byteArrayOf(1, 0))))
            // 头不解析，但连接保留，原始字节按普通 TCP 转发。
            val raw = channel.readInbound<ByteBuf>()
            try {
                assertEquals(header.size + 2, raw.readableBytes())
                assertTrue(channel.isOpen)
            } finally { raw.release() }
        } finally { channel.finishAndReleaseAll() }
    }

    @Test
    fun `soft fallback still closes blacklisted proxy header`() {
        val soft = config.copy(
            whitelist = config.whitelist.copy(mode = Config.WhitelistMode.SOFT_FALLBACK),
            blacklist = Config.BlacklistConfig(true, listOf("192.0.2.0/24"))
        )
        ProxyAccessControl.load(soft)
        val channel = ClientChannel(HAProxyDetector(logger, { soft }), "192.0.2.42")
        try {
            channel.writeInbound(Unpooled.copiedBuffer("PROXY TCP4 192.0.2.1 127.0.0.1 1 25565\r\n", Charsets.US_ASCII))
            assertFalse(channel.isOpen)
        } finally { channel.finishAndReleaseAll() }
    }

    @Test
    fun `stalled partial prefix is closed after read cycle`() {
        ProxyAccessControl.load(config)
        val channel = ClientChannel(HAProxyDetector(logger, { config }), "192.0.2.42")
        // 只发 "PRO"（部分匹配 V1 前缀）后停止发送；两个空读周期模拟对端静默后关闭。
        // 第二个 flushInbound 前连接可能已被关闭，用 flush 抛出的 ClosedChannelException 收尾。
        channel.writeInbound(Unpooled.wrappedBuffer("PRO".toByteArray(Charsets.US_ASCII)))
        assertNull(channel.readInbound<Any>())
        runCatching { channel.flushInbound() }
        runCatching { channel.flushInbound() }
        assertFalse(channel.isOpen, "部分前缀等待的连接应在连续空读周期后被关闭")
    }
}
