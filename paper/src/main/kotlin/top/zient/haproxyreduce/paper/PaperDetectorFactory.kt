package top.zient.haproxyreduce.paper

import org.slf4j.Logger
import top.zient.haproxyreduce.common.Config
import top.zient.haproxyreduce.common.ConnectionLogger
import top.zient.haproxyreduce.common.HAProxyDetector
import top.zient.haproxyreduce.common.ParsedProxyHeader

/** Paper/Folia detector 工厂：解析成功后走统一 ConnectionLogger 输出。 */
object PaperDetectorFactory {
    fun create(logger: Logger, configProvider: () -> Config, channelRemote: String): HAProxyDetector {
        val connectionLogger = ConnectionLogger(logger, configProvider)
        return HAProxyDetector(logger, configProvider) { header -> logParsed(channelRemote, header, connectionLogger) }
    }

    private fun logParsed(channelRemote: String, header: ParsedProxyHeader, connectionLogger: ConnectionLogger) {
        if (header.sourceAddress.isNotEmpty()) {
            connectionLogger.onHeaderParsed(header)
        }
    }
}
