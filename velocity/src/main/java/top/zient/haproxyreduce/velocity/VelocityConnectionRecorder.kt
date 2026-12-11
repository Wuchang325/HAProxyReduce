package top.zient.haproxyreduce.velocity

import org.slf4j.Logger
import top.zient.haproxyreduce.common.Config
import top.zient.haproxyreduce.common.ConnectionLogger
import top.zient.haproxyreduce.common.LogMessages
import top.zient.haproxyreduce.common.ParsedProxyHeader
import java.net.InetSocketAddress

/**
 * Velocity 连接记录（v4.0.0 内联解析回调版）。
 *
 * v3 的实现是独立 pipeline handler 监听 netty HAProxyMessage 并写 ConnectionTracker；
 * v4 改为 detector 解析成功后的同步回调。
 */
class VelocityConnectionRecorder(
    private val logger: Logger,
    private val configProvider: () -> Config
) {
    private val connectionLogger = ConnectionLogger(logger, configProvider)

    fun onHeaderParsed(channelRemote: String, header: ParsedProxyHeader) {
        if (header.sourceAddress.isEmpty()) return  // LOCAL/UNSPEC：无地址可记录
        val frpcAddr = channelRemote.removePrefix("/")
        if (header.sourceAddress.isNotEmpty()) {
            ConnectionTracker.recordConnection(
                channelAddr = channelRemote,
                realAddr = InetSocketAddress(header.sourceAddress, header.sourcePort).toString().substringAfter('/'),
                frpcAddr = frpcAddr
            )
        }
        connectionLogger.onHeaderParsed(header)
        if (configProvider().logging.debug) {
            logger.debug(LogMessages.CONNECTION_RECORDED, header.sourceAddress, header.sourcePort, frpcAddr, channelRemote)
        }
    }
}
