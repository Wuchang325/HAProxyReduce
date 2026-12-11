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
import io.netty.channel.ChannelInitializer
import org.bstats.velocity.Metrics.Factory
import org.slf4j.Logger
import top.zient.haproxyreduce.api.HAProxyReduceAPIImpl
import top.zient.haproxyreduce.common.Config
import top.zient.haproxyreduce.common.LogMessages
import top.zient.haproxyreduce.common.MetricsId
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
    private var restoreInitializer: (() -> Unit)? = null
    private var cleanupTask: ScheduledTask? = null
    private val registeredCommands = mutableListOf<CommandMeta>()
    @Volatile private var running = false

    @Subscribe
    fun onProxyInitialization(event: ProxyInitializeEvent) {
        try {
            check(isProxyEnabled()) { "请在 velocity.toml 中启用 proxy-protocol" }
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
        try {
            restoreInitializer?.invoke()
        } catch (e: Exception) {
            logger.warn("恢复 Velocity 通道初始化器失败", e)
        } finally {
            restoreInitializer = null
        }
        registeredCommands.forEach(server.commandManager::unregister)
        registeredCommands.clear()
        ConnectionTracker.clear()
        if (::api.isInitialized) HAProxyReduceAPIImpl.destroy()
    }

    private fun isProxyEnabled(): Boolean = try {
        val configuration = server.configuration
        configuration.javaClass.getMethod("isProxyProtocol").invoke(configuration) as Boolean
    } catch (e: Exception) {
        logger.warn(LogMessages.PROXY_PROTOCOL_DETECTION_FAILED, e)
        false
    }

    @Suppress("UNCHECKED_CAST")
    private fun inject() {
        val type = Class.forName("com.velocitypowered.proxy.network.ConnectionManager")
        val field = server.javaClass.declaredFields.firstOrNull { it.type == type }
            ?: error("找不到 Velocity ConnectionManager")
        field.isAccessible = true
        val manager = field.get(server)
        val holder = type.getMethod("getServerChannelInitializer").invoke(manager)
        val original = holder.javaClass.getMethod("get").invoke(holder) as ChannelInitializer<Channel>
        val replacement = DetectorInitializer(logger, api::getConfig, original)
        val setter = holder.javaClass.getMethod("set", ChannelInitializer::class.java)
        setter.invoke(holder, replacement)
        restoreInitializer = {
            // 避免覆盖其他插件在我们之后安装的初始化器。
            if (holder.javaClass.getMethod("get").invoke(holder) === replacement) setter.invoke(holder, original)
        }
        logger.info(LogMessages.CHANNEL_INITIALIZER_INJECTED_SUCCESS)
    }
}
