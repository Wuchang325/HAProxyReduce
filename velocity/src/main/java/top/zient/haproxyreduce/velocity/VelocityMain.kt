package top.zient.haproxyreduce.velocity

import com.google.inject.Inject
import com.velocitypowered.api.event.Subscribe
import com.velocitypowered.api.command.CommandMeta
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent
import com.velocitypowered.api.plugin.Plugin
import com.velocitypowered.api.plugin.PluginContainer
import com.velocitypowered.api.plugin.annotation.DataDirectory
import com.velocitypowered.api.proxy.ProxyServer
import com.velocitypowered.api.scheduler.ScheduledTask
import io.netty.channel.Channel
import org.bstats.velocity.Metrics.Factory
import org.slf4j.Logger
import top.zient.haproxyreduce.api.HAProxyReduceAPIImpl
import top.zient.haproxyreduce.common.Config
import top.zient.haproxyreduce.common.HAProxyDetector
import top.zient.haproxyreduce.common.LogMessages
import top.zient.haproxyreduce.common.MetricsId
import top.zient.haproxyreduce.common.PEHook
import top.zient.haproxyreduce.common.ProxyAccessControl
import java.nio.file.Path
import java.util.concurrent.TimeUnit

@Plugin(
    id = "haproxyreduce",
    name = "HAProxyReduce",
    version = "\${project.version}",
    description = "同时支持代理和直连连接",
    authors = ["Wuchang325"]
)
class VelocityMain @Inject constructor(
    private val server: ProxyServer,
    private val logger: Logger,
    @DataDirectory private val dataDirectory: Path,
    private val metricsFactory: Factory,
    private val pluginContainer: PluginContainer
) {
    private lateinit var api: HAProxyReduceAPIImpl
    private var peListener: com.github.retrooper.packetevents.event.PacketListenerCommon? = null
    private var cleanupTask: ScheduledTask? = null
    private val registeredCommands = mutableListOf<CommandMeta>()
    @Volatile private var running = false

    @Subscribe
    fun onProxyInitialization(event: ProxyInitializeEvent) {
        try {
            val configPath = dataDirectory.resolve("config.yml")
            api = HAProxyReduceAPIImpl.create(configPath, Config.load(configPath), logger)
            inject()
            server.eventManager.register(this, LoginListener(logger))
            val reloadMeta = server.commandManager.metaBuilder("haproxyreload").plugin(this).build()
            server.commandManager.register(reloadMeta, ReloadCommand())
            registeredCommands.add(reloadMeta)
            val statusMeta = server.commandManager.metaBuilder("haproxystatus").plugin(this).build()
            server.commandManager.register(statusMeta, StatusCommand())
            registeredCommands.add(statusMeta)
            running = true
            api.start()
            scheduleCleanup()
            metricsFactory.make(this, 31347).apply {
                addCustomChart(MetricsId.createWhitelistCountChart())
                addCustomChart(MetricsId.createWhitelistModeChart())
            }
            logger.info(LogMessages.CONFIG_LOADED, api.getConfig().whitelist.mode)
            logger.info(ProxyAccessControl.getModeDescription())
            logger.info(LogMessages.PLUGIN_ENABLED + " v" + pluginContainer.description.version.orElse("未知"))
        } catch (e: Exception) {
            shutdown()
            logger.error(LogMessages.INITIALIZATION_FAILED, e)
        }
    }

    /**
     * PE UserConnectEvent 注入：每个新连接在 init 期 addFirst detector（spike 实测位于 index 0，
     * 先于一切 handler 收到首字节）。不再包装 ServerChannelInitializer，也不再要求
     * velocity.toml 启用 proxy-protocol（检测由本插件全权负责）。
     */
    private fun inject() {
        val recorder = VelocityConnectionRecorder(logger, api::getConfig)
        peListener = PEHook.registerUserConnect { channel ->
            if (!channel.isActive || channel.eventLoop().inEventLoop().not()) {
                if (!channel.isActive) return@registerUserConnect
                channel.eventLoop().execute { injectDetector(channel, recorder) }
                return@registerUserConnect
            }
            injectDetector(channel, recorder)
        }
        logger.info(LogMessages.PE_LISTENER_REGISTERED)
    }

    private fun injectDetector(channel: Channel, recorder: VelocityConnectionRecorder) {
        if (!channel.isOpen || channel.pipeline().get("haproxy-detector") != null) return
        try {
            channel.pipeline().addFirst(
                "haproxy-detector",
                HAProxyDetector(logger, api::getConfig) { header ->
                    recorder.onHeaderParsed(channel.remoteAddress()?.toString() ?: "unknown", header)
                }
            )
        } catch (e: Exception) {
            logger.warn(LogMessages.CHANNEL_INJECTION_FAILED, e)
        }
    }

    @Synchronized
    private fun scheduleCleanup() {
        if (!running) return
        cleanupTask = server.scheduler.buildTask(this, Runnable { cleanupConnections() })
            .delay(api.getConfig().connectionTracker.cleanupInterval.toLong(), TimeUnit.MINUTES).schedule()
    }

    @Synchronized
    private fun cleanupConnections() {
        if (!running) return
        ConnectionTracker.cleanupOldConnections(api.getConfig().connectionTracker.timeout * 1000L)
        scheduleCleanup()
    }

    @Subscribe
    fun onProxyShutdown(event: ProxyShutdownEvent) {
        shutdown()
        logger.info(LogMessages.PLUGIN_DISABLED)
    }

    @Synchronized
    private fun shutdown() {
        running = false
        cleanupTask?.cancel()
        cleanupTask = null
        peListener?.let {
            try {
                PEHook.unregister(it)
            } catch (e: Exception) {
                logger.warn(LogMessages.PE_LISTENER_UNREGISTER_FAILED, e)
            }
        }
        peListener = null
        registeredCommands.forEach(server.commandManager::unregister)
        registeredCommands.clear()
        ConnectionTracker.clear()
        if (::api.isInitialized) HAProxyReduceAPIImpl.destroy()
    }
}
