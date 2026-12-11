package top.zient.haproxyreduce.common

import org.bstats.charts.CustomChart
import org.bstats.charts.SimplePie

object MetricsId {
    const val KEY_WHITELIST_MODE = "whitelist_mode"
    const val KEY_WHITELIST_COUNT = "whitelist_count"

    fun createWhitelistModeChart(): CustomChart = SimplePie(KEY_WHITELIST_MODE) {
        ProxyAccessControl.getStats().whitelistMode.name
    }

    fun createWhitelistCountChart(): CustomChart = SimplePie(KEY_WHITELIST_COUNT) {
        ProxyAccessControl.getStats().whitelistCount.toString()
    }
}
