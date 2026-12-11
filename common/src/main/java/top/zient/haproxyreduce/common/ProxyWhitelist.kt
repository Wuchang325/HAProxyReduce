package top.zient.haproxyreduce.common

import java.net.SocketAddress

/** 兼容旧接口，所有判断均委托给统一访问控制。 */
@Deprecated("Use ProxyAccessControl")
@Suppress("DEPRECATION")
class ProxyWhitelist private constructor(private val rules: ProxyAccessControl) {
    fun shouldParseHAProxy(address: SocketAddress): Boolean = rules.shouldParseHAProxy(address)
    fun checkAddress(address: SocketAddress): Boolean = rules.isWhitelisted(address)

    companion object {
        val whitelist: ProxyWhitelist?
            get() = ProxyAccessControl.accessControl?.let(::ProxyWhitelist)

        fun load(config: Config): ProxyWhitelist = ProxyWhitelist(ProxyAccessControl.load(config))
        fun shouldParse(address: SocketAddress?): Boolean = ProxyAccessControl.shouldParse(address)
        fun check(address: SocketAddress?): Boolean = ProxyAccessControl.isWhitelisted(address)
        fun getWarningFor(address: SocketAddress?, config: Config): String? = ProxyAccessControl.getWarningFor(address, config)
        fun getModeDescription(): String = ProxyAccessControl.getStats().whitelistMode.name
    }
}
