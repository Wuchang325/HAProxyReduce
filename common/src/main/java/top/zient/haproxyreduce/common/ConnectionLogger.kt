package top.zient.haproxyreduce.common

import org.slf4j.Logger

/**
 * 连接日志（v4.0.0 内联解析回调版）。
 *
 * v3 的实现是独立 pipeline handler 监听 netty HAProxyMessage；v4 改为 detector 解析成功后的
 * 同步回调（ParsedProxyHeader），不再占用 pipeline 槽位。
 */
class ConnectionLogger(private val logger: Logger, private val configProvider: () -> Config) {
    fun onHeaderParsed(header: ParsedProxyHeader) {
        logger.info(
            LogMessages.CONNECTION_LOG,
            header.sourceAddress,
            header.sourcePort,
            header.destinationAddress,
            header.destinationPort
        )
        if (configProvider().logging.debug) {
            logger.info(LogMessages.PROXY_VERSION, header.version)
            logger.info(LogMessages.PROXY_COMMAND, header.command)
            logger.info(LogMessages.SOURCE_ADDRESS, header.sourceAddress, header.sourcePort)
            logger.info(LogMessages.DESTINATION_ADDRESS, header.destinationAddress, header.destinationPort)
        }
    }
}
