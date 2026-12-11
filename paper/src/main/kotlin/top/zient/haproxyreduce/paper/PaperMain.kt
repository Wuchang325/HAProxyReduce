package top.zient.haproxyreduce.paper

import io.netty.channel.Channel
import org.bstats.bukkit.Metrics
import org.bukkit.plugin.java.JavaPlugin
import org.slf4j.LoggerFactory
import top.zient.haproxyreduce.api.HAProxyReduceAPIImpl
import top.zient.haproxyreduce.common.Config
import top.zient.haproxyreduce.common.LogMessages
import top.zient.haproxyreduce.common.MetricsId
import top.zient.haproxyreduce.common.PEHook
import top.zient.haproxyreduce.common.ProxyAccessControl

/**
 * Paper/Folia 入口（v4.0.0）：
 * - 移除 ProtocolLib 依赖与 ChannelActivationInterceptor 反射链；
 * - 注入点改为 PacketEvents UserConnectEvent（depend: [packetevents] 保证 PE 先启用）；
 * - 描述文件改 legacy plugin.yml（paper-plugin.yml 不支持 depend 语义的 PE 时序保证，且
 *   spike 已验证 legacy 形态在 Paper 26.4 正常加载）。
 */
class PaperMain : JavaPlugin() {
    private val log = LoggerFactory.getLogger("HAProxyReduce")
    private lateinit var api: HAProxyReduceAPIImpl
    private var commands: PaperCommands? = null
    private var peListener: com.github.retrooper.packetevents.event.PacketListenerCommon? = null

    override fun onEnable() {
        try {
            val serverType = detectServerType()
            check(serverType != "Unknown") { "仅支持 Paper 和 Folia" }
            val configPath = dataFolder.toPath().resolve("config.yml")
            api = HAProxyReduceAPIImpl.create(configPath, Config.load(configPath), log)
            inject()
            commands = PaperCommands(this).also { it.register() }
            api.start()
            Metrics(this, 31334).apply {
                addCustomChart(MetricsId.createWhitelistCountChart())
                addCustomChart(MetricsId.createWhitelistModeChart())
            }
            log.info(LogMessages.SERVER_ENVIRONMENT_DETECTED, serverType)
            log.info(LogMessages.CONFIG_LOADED, api.getConfig().whitelist.mode)
            log.info(ProxyAccessControl.getModeDescription())
            log.info(LogMessages.PLUGIN_ENABLED)
        } catch (e: Exception) {
            log.error(LogMessages.INITIALIZATION_FAILED, e)
            server.pluginManager.disablePlugin(this)
        }
    }

    private fun detectServerType(): String = when {
        classExists("io.papermc.paper.threadedregions.RegionizedServer") -> "Folia"
        classExists("io.papermc.paper.configuration.GlobalConfiguration") -> "Paper"
        else -> "Unknown"
    }

    private fun classExists(name: String): Boolean = try {
        Class.forName(name)
        true
    } catch (_: ClassNotFoundException) { false }

    /** PE UserConnectEvent 注入：新连接 init 期 addFirst detector（先于一切 handler）。 */
    private fun inject() {
        peListener = PEHook.registerUserConnect { channel -> injectDetector(channel) }
        log.info(LogMessages.PE_LISTENER_REGISTERED)
    }

    private fun injectDetector(channel: Channel) {
        if (!channel.isOpen || channel.pipeline().get("haproxy-detector") != null) return
        try {
            val detector = PaperDetectorFactory.create(log, api::getConfig, channel.remoteAddress()?.toString() ?: "unknown")
            if (channel.eventLoop().inEventLoop()) {
                channel.pipeline().addFirst("haproxy-detector", detector)
            } else {
                channel.eventLoop().execute {
                    if (channel.isOpen && channel.pipeline().get("haproxy-detector") == null) {
                        channel.pipeline().addFirst("haproxy-detector", detector)
                    }
                }
            }
        } catch (e: Exception) {
            log.warn(LogMessages.CHANNEL_INJECTION_FAILED, e)
        }
    }

    override fun onDisable() {
        peListener?.let {
            try {
                PEHook.unregister(it)
            } catch (e: Exception) {
                log.warn(LogMessages.PE_LISTENER_UNREGISTER_FAILED, e)
            }
        }
        peListener = null
        commands?.close()
        commands = null
        if (::api.isInitialized) HAProxyReduceAPIImpl.destroy()
        log.info(LogMessages.PLUGIN_DISABLED)
    }
}
