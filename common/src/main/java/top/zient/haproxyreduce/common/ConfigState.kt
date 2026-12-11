package top.zient.haproxyreduce.common

import java.util.Collections

/** 一次发布配置和已编译的规则，避免读取到不同版本的状态。 */
internal object ConfigState {
    data class Snapshot(val config: Config, val accessControl: ProxyAccessControl)

    @Volatile
    var snapshot: Snapshot? = null
        private set

    fun prepare(config: Config): Snapshot {
        config.validate()
        val frozen = config.copy(
            whitelist = config.whitelist.copy(ips = Collections.unmodifiableList(config.whitelist.ips.toList())),
            blacklist = config.blacklist.copy(ips = Collections.unmodifiableList(config.blacklist.ips.toList()))
        )
        return Snapshot(frozen, ProxyAccessControl.compile(frozen))
    }

    fun publish(snapshot: Snapshot) {
        this.snapshot = snapshot
        ProxyAccessControl.clearWarnings()
    }

    fun clear() {
        snapshot = null
        ProxyAccessControl.clearWarnings()
    }
}
