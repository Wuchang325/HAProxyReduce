package top.zient.haproxyreduce.common

import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketAddress

/** 黑名单优先；规则仅控制是否信任 PROXY 头，不限制普通直连。 */
class ProxyAccessControl private constructor(
    private val whitelistEntries: List<CIDR>,
    private val blacklistEntries: List<CIDR>,
    private val whitelistMode: Config.WhitelistMode,
    private val blacklistEnabled: Boolean
) {
    fun shouldParseHAProxy(address: SocketAddress): Boolean =
        !isBlacklisted(address) && isWhitelisted(address)

    fun isAllowed(address: SocketAddress): Boolean = shouldParseHAProxy(address)

    fun isBlacklisted(address: SocketAddress): Boolean =
        blacklistEnabled && matches(address, blacklistEntries)

    fun isWhitelisted(address: SocketAddress): Boolean = when (whitelistMode) {
        Config.WhitelistMode.DISABLED -> true
        Config.WhitelistMode.EMPTY_ALLOW_ALL -> whitelistEntries.isEmpty() || matches(address, whitelistEntries)
        Config.WhitelistMode.EMPTY_DENY_ALL -> matches(address, whitelistEntries)
        Config.WhitelistMode.SOFT_FALLBACK -> matches(address, whitelistEntries)
    }

    /** SOFT_FALLBACK 模式下，名单外来源发送的 PROXY 头降级为普通直连而不是断连。 */
    fun shouldSoftFallback(address: SocketAddress): Boolean =
        whitelistMode == Config.WhitelistMode.SOFT_FALLBACK && !isWhitelisted(address) && !isBlacklisted(address)

    private fun matches(address: SocketAddress, entries: List<CIDR>): Boolean =
        (address as? InetSocketAddress)?.address?.let { ip -> entries.any { it.contains(ip) } } ?: false

    companion object {
        val accessControl: ProxyAccessControl?
            get() = ConfigState.snapshot?.accessControl

        private val warnings = object : LinkedHashMap<InetAddress, Boolean>(128, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<InetAddress, Boolean>): Boolean = size > 4096
        }

        internal fun clearWarnings() = synchronized(warnings) { warnings.clear() }

        internal fun compile(config: Config): ProxyAccessControl = ProxyAccessControl(
            config.whitelist.ips.flatMap(CIDR::parse),
            config.blacklist.ips.flatMap(CIDR::parse),
            config.whitelist.mode,
            config.blacklist.enabled
        )

        fun load(config: Config): ProxyAccessControl {
            val snapshot = ConfigState.prepare(config)
            ConfigState.publish(snapshot)
            return snapshot.accessControl
        }

        fun shouldParse(address: SocketAddress?): Boolean =
            address?.let { accessControl?.shouldParseHAProxy(it) } ?: false

        fun shouldSoftFallback(address: SocketAddress?): Boolean =
            address?.let { accessControl?.shouldSoftFallback(it) } ?: false

        fun isAllowed(address: SocketAddress?): Boolean = shouldParse(address)

        fun isBlacklisted(address: SocketAddress?): Boolean =
            address?.let { accessControl?.isBlacklisted(it) } ?: false

        fun isWhitelisted(address: SocketAddress?): Boolean =
            address?.let { accessControl?.isWhitelisted(it) } ?: false

        fun getWarningFor(address: SocketAddress?, config: Config): String? {
            val ip = (address as? InetSocketAddress)?.address ?: return null
            val rules = accessControl ?: return null
            val reason = when {
                rules.isBlacklisted(address) -> "该地址在黑名单中"
                !rules.isWhitelisted(address) && !rules.shouldSoftFallback(address) -> "该地址不在白名单中"
                rules.shouldSoftFallback(address) -> "该地址不在白名单中，降级为普通直连"
                else -> return null
            }
            if (config.logging.warnOnce && synchronized(warnings) { warnings.put(ip, true) != null }) return null
            return "拒绝来自 ${ip.hostAddress} 的代理连接：$reason"
        }

        fun getModeDescription(): String = accessControl?.let {
            "白名单模式: ${it.whitelistMode} (黑名单${if (it.blacklistEnabled) "已启用" else "已禁用"})"
        } ?: "未加载"

        fun getStats(): AccessControlStats = accessControl?.let {
            AccessControlStats(it.whitelistEntries.size, it.blacklistEntries.size, it.whitelistMode, it.blacklistEnabled)
        } ?: AccessControlStats()
    }

    data class AccessControlStats(
        val whitelistCount: Int = 0,
        val blacklistCount: Int = 0,
        val whitelistMode: Config.WhitelistMode = Config.WhitelistMode.DISABLED,
        val blacklistEnabled: Boolean = false
    )
}
