package top.zient.haproxyreduce.velocity

import org.slf4j.LoggerFactory
import top.zient.haproxyreduce.common.LogMessages
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

object ConnectionTracker {
    private val pendingConnections = ConcurrentHashMap<String, ConnectionInfo>()
    private val playerConnections = ConcurrentHashMap<UUID, ConnectionInfo>()
    private val logger = LoggerFactory.getLogger("HAProxyReduce")

    data class ConnectionInfo(
        val realAddr: String,
        val frpcAddr: String,
        val channelAddr: String,
        val timestamp: Long = System.currentTimeMillis()
    )

    /**
     * 记录连接
     */
    fun recordConnection(channelAddr: String, realAddr: String, frpcAddr: String) {
        pendingConnections[channelAddr] = ConnectionInfo(realAddr, frpcAddr, channelAddr)
        logger.debug(LogMessages.CONNECTION_TRACKED, channelAddr, realAddr)
    }

    /**
     * 通过 UUID 关联并输出。回退匹配使用原子 removeIf 防止并发下两连接命中同一条记录。
     */
    fun associateAndLog(playerUUID: UUID, username: String, channelAddr: String): ConnectionInfo? {
        val direct = pendingConnections.remove(channelAddr)
        val info = direct ?: run {
            val localAddr = channelAddr.substringAfter('/')
            // 原子移除第一条 realAddr 匹配的记录，避免 firstOrNull + remove 两步竞态。
            var found: ConnectionInfo? = null
            pendingConnections.entries.removeIf { (_, value) ->
                if (found == null && value.realAddr == localAddr) {
                    found = value
                    true
                } else false
            }
            found
        }

        if (info != null) {
            playerConnections[playerUUID] = info
            logger.info(LogMessages.CONNECTION_ASSOCIATED, username, info.realAddr, info.frpcAddr)
            return info
        }

        logger.debug(LogMessages.CONNECTION_NOT_FOUND, channelAddr)
        return null
    }

    /**
     * 玩家断开时清理
     */
    fun removePlayer(playerUUID: UUID) {
        playerConnections.remove(playerUUID)
    }

    fun clear() {
        pendingConnections.clear()
        playerConnections.clear()
    }

    /**
     * 清理超时的待处理连接
     */
    fun cleanupOldConnections(maxAgeMs: Long = 30000) {
        val now = System.currentTimeMillis()
        pendingConnections.entries.removeIf { (_, value) ->
            (now - value.timestamp) > maxAgeMs
        }
    }
}
