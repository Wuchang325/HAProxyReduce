package top.zient.haproxyreduce.common

import io.netty.buffer.ByteBuf
import io.netty.channel.ChannelHandler
import io.netty.channel.ChannelHandlerContext
import io.netty.handler.codec.ByteToMessageDecoder
import io.netty.handler.codec.haproxy.HAProxyMessageDecoder
import org.slf4j.Logger

/** 两个平台共用的协议探测器，按前缀逐字节判断，支持短直连包和分片代理头。 */
open class HAProxyDetector(
    private val logger: Logger,
    private val configProvider: () -> Config,
    private val connectionLogger: (() -> ChannelHandler)? = null
) : ByteToMessageDecoder() {
    init { isSingleDecode = true }

    /** 前缀部分匹配但缓冲不足时置位；同一读周期结束后仍不满足即视为僵死连接。 */
    private var pendingPrefixWait = false

    /** 本读周期内是否有新字节进入缓冲；用于区分「分片头正常分批到达」与「对端停止发送」。 */
    private var sawNewInput = false

    /** 连续无新输入的读周期数；达到 2 视为对端停止发送。 */
    private var idleReadCycles = 0

    override fun decode(ctx: ChannelHandlerContext, input: ByteBuf, out: MutableList<Any>) {
        pendingPrefixWait = false
        if (!input.isReadable) return
        val v1 = matchesPrefix(input, V1_PREFIX)
        val v2 = matchesPrefix(input, V2_PREFIX)
        if (!v1 && !v2) {
            ctx.pipeline().remove(this)
            return
        }
        if ((v1 && input.readableBytes() < V1_PREFIX.size) || (v2 && input.readableBytes() < V2_PREFIX.size)) {
            pendingPrefixWait = true
            return
        }

        val config = configProvider()
        val remote = ctx.channel().remoteAddress()
        if (!ProxyAccessControl.shouldParse(remote)) {
            // SOFT_FALLBACK：名单外来源不解析头，降级为普通直连放行（黑名单仍断连）。
            if (ProxyAccessControl.shouldSoftFallback(remote)) {
                ProxyAccessControl.getWarningFor(remote, config)?.let(logger::warn)
                ctx.pipeline().remove(this)
                return
            }
            ProxyAccessControl.getWarningFor(remote, config)?.let(logger::warn)
            // 不向 Minecraft 解码器传递未受信任的 PROXY 头。
            input.skipBytes(input.readableBytes())
            ctx.close()
            return
        }
        try {
            val pipeline = ctx.pipeline()
            // 先把解码器放在探测器之后，再移除探测器；累计字节会传给新解码器。
            pipeline.addAfter(ctx.name(), "haproxy-decoder", HAProxyMessageDecoder())
            connectionLogger?.let { pipeline.addAfter("haproxy-decoder", "haproxy-logger", it()) }
            if (config.logging.debug) logger.info(LogMessages.HAPROXY_PROTOCOL_ENABLED, remote)
            pipeline.remove(this)
        } catch (e: Exception) {
            logger.warn(LogMessages.PROXY_DETECTION_EXCEPTION, e)
            input.skipBytes(input.readableBytes())
            ctx.close()
        }
    }

    override fun channelRead(ctx: ChannelHandlerContext, msg: Any) {
        sawNewInput = true
        super.channelRead(ctx, msg)
    }

    override fun channelReadComplete(ctx: ChannelHandlerContext) {
        // 前缀部分匹配时 decode 返回等待更多字节。分片头分批到达时每个读周期都有新输入，
        // 不会误关；连续两个读周期没有任何新输入却仍停在部分前缀等待，说明对端停止发送
        // （半开的探测/僵死连接），主动关闭避免连接无超时挂起。
        if (pendingPrefixWait && !sawNewInput && !ctx.channel().closeFuture().isDone) {
            if (++idleReadCycles >= 2) {
                pendingPrefixWait = false
                idleReadCycles = 0
                logger.debug(LogMessages.DETECTION_TIMEOUT, ctx.channel().remoteAddress())
                ctx.close()
                return
            }
        } else {
            idleReadCycles = 0
        }
        sawNewInput = false
        ctx.fireChannelReadComplete()
    }

    private fun matchesPrefix(input: ByteBuf, prefix: ByteArray): Boolean {
        val size = minOf(input.readableBytes(), prefix.size)
        return (0 until size).all { input.getByte(input.readerIndex() + it) == prefix[it] }
    }

    companion object {
        private val V1_PREFIX = "PROXY ".toByteArray(Charsets.US_ASCII)
        private val V2_PREFIX = byteArrayOf(13, 10, 13, 10, 0, 13, 10, 81, 85, 73, 84, 10)
    }
}
