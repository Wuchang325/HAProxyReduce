package top.zient.haproxyreduce.common

import io.netty.buffer.ByteBuf
import io.netty.channel.ChannelHandler
import io.netty.channel.ChannelHandlerContext
import io.netty.handler.codec.ByteToMessageDecoder
import org.slf4j.Logger

/**
 * 两个平台共用的协议探测器（v4.0.0 内联解析版）。
 *
 * 注入时机：PE UserConnectEvent 后 addFirst，位于 pipeline index 0，抢在任何数据 handler 之前。
 * 处理流程：
 * 1. 前缀匹配 PROXY v1（"PROXY "）或 v2（二进制签名）；不匹配即自移除，直连零干扰；
 * 2. 前缀部分匹配且缓冲不足时等待（分片头），连续两个读周期无新输入视为对端静默并关闭；
 * 3. 访问控制决定是否解析：名单外来源按 SOFT_FALLBACK 降级直连或断连（黑名单优先）；
 * 4. 内联解析成功后 skipBytes 剥头，[onHeaderParsed] 回调（连接日志）后剩余字节原样透传。
 */
open class HAProxyDetector(
    private val logger: Logger,
    private val configProvider: () -> Config,
    private val onHeaderParsed: ((ParsedProxyHeader) -> Unit)? = null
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
        val isV2 = ProxyHeaderParser.isV2(input)
        val isV1 = !isV2 && matchesPrefix(input, V1_PREFIX)
        if (!isV1 && !isV2) {
            // 直连：首包非 PROXY 头，移除自身，后续字节不再经过本 handler。
            ctx.pipeline().remove(this)
            return
        }
        val prefix = if (isV2) V2_SIGNATURE else V1_PREFIX
        if (input.readableBytes() < prefix.size) {
            pendingPrefixWait = true
            return
        }

        val config = configProvider()
        val remote = ctx.channel().remoteAddress()
        if (!ProxyAccessControl.shouldParse(remote)) {
            ProxyAccessControl.getWarningFor(remote, config)?.let(logger::warn)
            // SOFT_FALLBACK：名单外来源不解析头，降级为普通直连放行（黑名单仍断连）。
            if (ProxyAccessControl.shouldSoftFallback(remote)) {
                ctx.pipeline().remove(this)
                return
            }
            // 不向 Minecraft 解码器传递未受信任的 PROXY 头。
            input.skipBytes(input.readableBytes())
            ctx.close()
            return
        }

        val result = if (isV2) ProxyHeaderParser.parseV2(input) else ProxyHeaderParser.parseV1(input)
        when (result) {
            is ProxyHeaderParser.Result.NeedMore -> {
                pendingPrefixWait = true
                return
            }
            is ProxyHeaderParser.Result.Malformed -> {
                logger.warn(LogMessages.PROXY_DETECTION_EXCEPTION, result.reason)
                input.skipBytes(input.readableBytes())
                ctx.close()
                return
            }
            is ProxyHeaderParser.Result.Ok -> {
                if (config.logging.debug) logger.info(LogMessages.HAPROXY_PROTOCOL_ENABLED, remote)
                onHeaderParsed?.invoke(result.header)
                // 剥头：剩余字节即 MC 流量，由 fireChannelRead 的 super 透传给下游。
                input.skipBytes(result.headerLength)
            }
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
        private val V2_SIGNATURE = byteArrayOf(13, 10, 13, 10, 0, 13, 10, 81, 85, 73, 84, 10)
    }
}
