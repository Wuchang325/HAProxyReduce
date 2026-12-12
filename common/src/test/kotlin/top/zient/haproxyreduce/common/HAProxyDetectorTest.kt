package top.zient.haproxyreduce.common

import io.netty.buffer.ByteBuf
import io.netty.buffer.Unpooled
import io.netty.channel.ChannelHandler
import io.netty.channel.embedded.EmbeddedChannel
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

    /** v2 二进制头构造：sig(12) + vercmd + famproto + len(2) + addr(16, TCP4)。 */
    private fun v2Header(src: String = "192.0.2.42", dst: String = "127.0.0.1", srcPort: Int = 12345, dstPort: Int = 25565): ByteArray {
        val sig = byteArrayOf(13, 10, 13, 10, 0, 13, 10, 81, 85, 73, 84, 10)
        val addr = ByteArray(16)
        val srcBytes = java.net.InetAddress.getByName(src).address
        val dstBytes = java.net.InetAddress.getByName(dst).address
        // PROXY v2 标准地址块: src(4) + srcPort(2) + dst(4) + dstPort(2)
        srcBytes.copyInto(addr, 0)
        addr[4] = ((srcPort shr 8) and 0xFF).toByte(); addr[5] = (srcPort and 0xFF).toByte()
        dstBytes.copyInto(addr, 6)
        addr[10] = ((dstPort shr 8) and 0xFF).toByte(); addr[11] = (dstPort and 0xFF).toByte()
        val verCmd = 0x21 // v2 PROXY
        val famProto = 0x11 // AF_INET TCP
        val len = 16
        return sig + byteArrayOf(verCmd.toByte(), famProto.toByte(), ((len shr 8) and 0xFF).toByte(), (len and 0xFF).toByte()) + addr
    }

    @Test
    fun `both protocol versions parse fragmented headers and preserve following payload`() {
        ProxyAccessControl.load(config)
        // v1 文本头分片
        val v1 = "PROXY TCP4 192.0.2.42 127.0.0.1 12345 25565\r\n".toByteArray(Charsets.US_ASCII)
        var gotV1: ParsedProxyHeader? = null
        val channelV1 = ClientChannel(HAProxyDetector(logger, { config }, { gotV1 = it }), "127.0.0.1")
        try {
            var i = 0
            while (i < v1.size && channelV1.isOpen) {
                channelV1.writeInbound(Unpooled.wrappedBuffer(byteArrayOf(v1[i])))
                i++
            }
            assertEquals("192.0.2.42", gotV1?.sourceAddress)
            assertTrue(channelV1.writeInbound(Unpooled.wrappedBuffer(byteArrayOf(1, 0))))
            channelV1.readInbound<ByteBuf>().release()
        } finally { channelV1.finishAndReleaseAll() }

        // v2 二进制头分片
        val v2 = v2Header()
        var gotV2: ParsedProxyHeader? = null
        val channelV2 = ClientChannel(HAProxyDetector(logger, { config }, { gotV2 = it }), "127.0.0.1")
        try {
            var i = 0
            while (i < v2.size && channelV2.isOpen) {
                channelV2.writeInbound(Unpooled.wrappedBuffer(byteArrayOf(v2[i])))
                i++
            }
            assertEquals("192.0.2.42", gotV2?.sourceAddress)
            assertEquals(12345, gotV2?.sourcePort)
            assertEquals("127.0.0.1", gotV2?.destinationAddress)
            assertEquals(25565, gotV2?.destinationPort)
            assertEquals(ProxyVersion.V2, gotV2?.version)
            assertTrue(channelV2.writeInbound(Unpooled.wrappedBuffer(byteArrayOf(1, 0))))
            channelV2.readInbound<ByteBuf>().release()
        } finally { channelV2.finishAndReleaseAll() }
    }

    @Test
    fun `coalesced header and payload are forwarded in order`() {
        ProxyAccessControl.load(config)
        val channel = ClientChannel(HAProxyDetector(logger, { config }), "127.0.0.1")
        try {
            val header = "PROXY TCP4 192.0.2.42 127.0.0.1 12345 25565\r\n".toByteArray(Charsets.US_ASCII)
            assertTrue(channel.writeInbound(Unpooled.wrappedBuffer(header + byteArrayOf(1, 0))))
            val payload = channel.readInbound<ByteBuf>()
            try { assertEquals(2, payload.readableBytes()) } finally { payload.release() }
        } finally { channel.finishAndReleaseAll() }
    }

    @Test
    fun `v2 coalesced header and payload are forwarded in order`() {
        ProxyAccessControl.load(config)
        val channel = ClientChannel(HAProxyDetector(logger, { config }), "127.0.0.1")
        try {
            assertTrue(channel.writeInbound(Unpooled.wrappedBuffer(v2Header() + byteArrayOf(1, 0))))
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
            // 头不解析，但连接保留，原始字节（含 PROXY 头）按普通 TCP 转发。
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
        channel.writeInbound(Unpooled.wrappedBuffer("PRO".toByteArray(Charsets.US_ASCII)))
        assertNull(channel.readInbound<Any>())
        runCatching { channel.flushInbound() }
        runCatching { channel.flushInbound() }
        assertFalse(channel.isOpen, "部分前缀等待的连接应在连续空读周期后被关闭")
    }

    @Test
    fun `stalled partial v2 prefix is closed after read cycle`() {
        ProxyAccessControl.load(config)
        val channel = ClientChannel(HAProxyDetector(logger, { config }), "192.0.2.42")
        // 只发 v2 签名前 4 字节（部分匹配）
        channel.writeInbound(Unpooled.wrappedBuffer(byteArrayOf(13, 10, 13, 10)))
        assertNull(channel.readInbound<Any>())
        runCatching { channel.flushInbound() }
        runCatching { channel.flushInbound() }
        assertFalse(channel.isOpen, "v2 部分前缀等待的连接应在连续空读周期后被关闭")
    }

    @Test
    fun `status ping like first byte passes through without touching detector`() {
        ProxyAccessControl.load(config)
        val channel = ClientChannel(HAProxyDetector(logger, { config }), "127.0.0.1")
        try {
            // 模拟 status ping 的首字节（0x10 长度前缀），非 PROXY 头
            assertTrue(channel.writeInbound(Unpooled.wrappedBuffer(byteArrayOf(0x10, 0x00, 0x76, 0x09))))
            val packet = channel.readInbound<ByteBuf>()
            try { assertEquals(4, packet.readableBytes()) } finally { packet.release() }
            assertTrue(channel.isOpen)
        } finally { channel.finishAndReleaseAll() }
    }

    @Test
    fun `header parse callback receives source address`() {
        ProxyAccessControl.load(config)
        var received: ParsedProxyHeader? = null
        val channel = ClientChannel(
            HAProxyDetector(logger, { config }, { header -> received = header }),
            "127.0.0.1"
        )
        try {
            channel.writeInbound(Unpooled.wrappedBuffer(v2Header(src = "203.0.113.7", srcPort = 5555) + byteArrayOf(1)))
            val payload = channel.readInbound<ByteBuf>()
            try { assertEquals(1, payload.readableBytes()) } finally { payload.release() }
            assertEquals("203.0.113.7", received?.sourceAddress)
            assertEquals(5555, received?.sourcePort)
        } finally { channel.finishAndReleaseAll() }
    }

    @Test
    fun `malformed v2 length closes connection`() {
        ProxyAccessControl.load(config)
        val channel = ClientChannel(HAProxyDetector(logger, { config }), "127.0.0.1")
        try {
            // verCmd=0x21 但声明 len=0xFFFF 而实际只有 16 字节地址块
            val sig = byteArrayOf(13, 10, 13, 10, 0, 13, 10, 81, 85, 73, 84, 10)
            val evil = sig + byteArrayOf(0x21, 0x11, 0xFF.toByte(), 0xFF.toByte()) + ByteArray(16)
            channel.writeInbound(Unpooled.wrappedBuffer(evil))
            // 声明超长但输入不足 → NeedMore 等待；连续两个空读周期后按僵死连接关闭。
            runCatching { channel.flushInbound() }
            runCatching { channel.flushInbound() }
            assertFalse(channel.isOpen, "声明超长但输入不足的 v2 头应按僵死连接关闭")
        } finally { channel.finishAndReleaseAll() }
    }

    @Test
    fun `ipv6 v2 header parses`() {
        ProxyAccessControl.load(config)
        var got: ParsedProxyHeader? = null
        val channel = ClientChannel(HAProxyDetector(logger, { config }, { got = it }), "127.0.0.1")
        try {
            val sig = byteArrayOf(13, 10, 13, 10, 0, 13, 10, 81, 85, 73, 84, 10)
            val addr = ByteArray(36)
            java.net.InetAddress.getByName("2001:db8::1").address.copyInto(addr, 0)
            addr[16] = 0x30; addr[17] = 0x39 // srcPort 12345
            java.net.InetAddress.getByName("2001:db8::2").address.copyInto(addr, 18)
            addr[34] = 0x63; addr[35] = 0xDD.toByte() // dstPort 25565
            val hdr = sig + byteArrayOf(0x21, 0x21, 0x00, 36) + addr + byteArrayOf(1, 2)
            assertTrue(channel.writeInbound(Unpooled.wrappedBuffer(hdr)))
            val payload = channel.readInbound<ByteBuf>()
            try { assertEquals(2, payload.readableBytes()) } finally { payload.release() }
            assertEquals("2001:db8:0:0:0:0:0:1", got?.sourceAddress)
            assertEquals(12345, got?.sourcePort)
            assertEquals("2001:db8:0:0:0:0:0:2", got?.destinationAddress)
            assertEquals(25565, got?.destinationPort)
        } finally { channel.finishAndReleaseAll() }
    }
}
