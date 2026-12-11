package top.zient.haproxyreduce.api

import org.slf4j.Logger
import org.slf4j.LoggerFactory
import top.zient.haproxyreduce.common.Config
import top.zient.haproxyreduce.common.ConfigHotReloader
import top.zient.haproxyreduce.common.ConfigState
import top.zient.haproxyreduce.common.LogMessages
import top.zient.haproxyreduce.common.ProxyAccessControl
import java.net.SocketAddress
import java.nio.file.Path

/** 手动、自动和 API 更新共用一个配置快照及写入锁。 */
class HAProxyReduceAPIImpl private constructor(
    private val configPath: Path,
    initialConfig: Config,
    private val logger: Logger
) : HAProxyReduceAPI, AutoCloseable {
    private val hotReloader = ConfigHotReloader(configPath, logger) { reloadConfig() }
    private var closed = false

    init {
        ConfigState.publish(ConfigState.prepare(initialConfig))
    }

    fun start() = hotReloader.start(getConfig())

    override fun shouldParseHAProxy(address: SocketAddress?): Boolean = ProxyAccessControl.shouldParse(address)
    override fun isAllowed(address: SocketAddress?): Boolean = ProxyAccessControl.isAllowed(address)
    override fun isBlacklisted(address: SocketAddress?): Boolean = ProxyAccessControl.isBlacklisted(address)
    override fun isWhitelisted(address: SocketAddress?): Boolean = ProxyAccessControl.isWhitelisted(address)
    override fun getConfig(): Config = checkNotNull(ConfigState.snapshot) { "HAProxyReduce 未启用" }.config
    override fun getAccessControlStats(): ProxyAccessControl.AccessControlStats = ProxyAccessControl.getStats()
    override fun getWhitelist(): List<String> = getConfig().whitelist.ips
    override fun getBlacklist(): List<String> = getConfig().blacklist.ips

    @Synchronized
    override fun reloadConfig(): Boolean {
        if (closed) return false
        return try {
            val fingerprint = Config.fingerprint(configPath)
            applyConfig(ConfigState.prepare(Config.load(configPath)), fingerprint)
            logger.info(LogMessages.CONFIG_RELOAD_COMPLETE + ": " + ProxyAccessControl.getModeDescription())
            true
        } catch (e: Exception) {
            logger.error(LogMessages.CONFIG_RELOAD_FAILED, e)
            false
        }
    }

    override fun addToWhitelist(ip: String): Boolean = updateList(ip, whitelist = true, add = true)
    override fun removeFromWhitelist(ip: String): Boolean = updateList(ip, whitelist = true, add = false)
    override fun addToBlacklist(ip: String): Boolean = updateList(ip, whitelist = false, add = true)
    override fun removeFromBlacklist(ip: String): Boolean = updateList(ip, whitelist = false, add = false)

    @Synchronized
    private fun updateList(ip: String, whitelist: Boolean, add: Boolean): Boolean {
        if (closed) return false
        return try {
            val current = getConfig()
            val ips = (if (whitelist) current.whitelist.ips else current.blacklist.ips).toMutableList()
            if (add) {
                if (ip in ips) return false
                ips.add(ip)
            } else if (!ips.remove(ip)) return false
            val updated = if (whitelist) current.copy(whitelist = current.whitelist.copy(ips = ips))
            else current.copy(blacklist = current.blacklist.copy(ips = ips, enabled = current.blacklist.enabled || add))
            val snapshot = ConfigState.prepare(updated)
            val fingerprint = snapshot.config.save(configPath)
            applyConfig(snapshot, fingerprint)
            true
        } catch (e: Exception) {
            logger.error("更新代理访问规则失败", e)
            false
        }
    }

    private fun applyConfig(snapshot: ConfigState.Snapshot, fingerprint: String) {
        ConfigState.publish(snapshot)
        hotReloader.markReloaded(fingerprint)
        hotReloader.start(snapshot.config)
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        hotReloader.stop()
        ConfigState.clear()
    }

    companion object {
        @Volatile
        var instance: HAProxyReduceAPIImpl? = null
            private set

        @Synchronized
        @JvmOverloads
        fun create(configPath: Path, config: Config, logger: Logger = LoggerFactory.getLogger("HAProxyReduce")): HAProxyReduceAPIImpl {
            val snapshot = ConfigState.prepare(config)
            instance?.close()
            return HAProxyReduceAPIImpl(configPath, snapshot.config, logger).also { instance = it }
        }

        @Synchronized
        fun destroy() {
            instance?.close()
            instance = null
            ConfigState.clear()
        }
    }
}
