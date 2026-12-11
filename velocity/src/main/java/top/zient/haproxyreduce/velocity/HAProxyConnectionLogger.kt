package top.zient.haproxyreduce.velocity

import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInboundHandlerAdapter
import io.netty.handler.codec.haproxy.HAProxyMessage
import org.slf4j.Logger
import top.zient.haproxyreduce.common.LogMessages
import top.zient.haproxyreduce.common.Config
import java.net.InetSocketAddress

/**
 * 记录玩家连接信息到 ConnectionTracker
 */
class HAProxyConnectionLogger(private val logger: Logger, private val configProvider: () -> Config) : ChannelInboundHandlerAdapter() {

    override fun channelRead(ctx: ChannelHandlerContext, msg: Any) {
        if (msg is HAProxyMessage) {
            val sourceAddress = msg.sourceAddress()
            val sourcePort = msg.sourcePort()

            val proxyChannelAddr = ctx.channel().remoteAddress()?.toString() ?: "unknown"
            val frpcAddr = proxyChannelAddr.removePrefix("/")
            if (sourceAddress != null) ConnectionTracker.recordConnection(
                channelAddr = proxyChannelAddr,
                realAddr = InetSocketAddress(sourceAddress, sourcePort).toString().substringAfter('/'),
                frpcAddr = frpcAddr
            )

            if (configProvider().logging.debug) {
                logger.info(LogMessages.CONNECTION_RECORDED, sourceAddress, sourcePort, frpcAddr, proxyChannelAddr)
            }
        }

        super.channelRead(ctx, msg)
    }

    override fun exceptionCaught(ctx: ChannelHandlerContext, cause: Throwable) {
        logger.warn(LogMessages.HAPROXY_CONNECTION_LOG_EXCEPTION, cause)
        ctx.fireExceptionCaught(cause)
    }
}
