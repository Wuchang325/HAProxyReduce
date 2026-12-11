package top.zient.haproxyreduce.common

import top.zient.haproxyreduce.api.HAProxyReduceAPI

/** 平台只负责权限检查和输出，命令内容共用 API 状态。 */
object CommandService {
    const val RELOAD = "haproxyreload"
    const val STATUS = "haproxystatus"
    fun permission(command: String): String = when (command) {
        RELOAD -> "haproxyreduce.reload"
        STATUS -> "haproxyreduce.status"
        else -> error("未知命令: $command")
    }

    fun execute(command: String): String {
        val api = HAProxyReduceAPI.getInstance() ?: return "HAProxyReduce 未启用"
        return when (command) {
            RELOAD -> if (api.reloadConfig()) "配置重载成功" else "配置重载失败，请查看日志"
            STATUS -> {
                val config = api.getConfig()
                "HAProxyReduce 状态：白名单模式=${config.whitelist.mode} 白名单=${config.whitelist.ips.size} " +
                    "黑名单=${config.blacklist.ips.size} 黑名单启用=${config.blacklist.enabled} 热重载=${config.hotReload.enabled}"
            }
            else -> error("未知命令: $command")
        }
    }
}
