package top.zient.haproxyreduce.paper

import com.comphenix.protocol.ProtocolLibrary
import com.comphenix.protocol.reflect.FuzzyReflection
import io.netty.channel.Channel
import io.netty.channel.ChannelHandler
import io.netty.channel.ChannelInboundHandler
import io.netty.channel.ChannelPipeline
import io.netty.handler.codec.haproxy.HAProxyMessageDecoder
import org.bstats.bukkit.Metrics
import org.bukkit.plugin.java.JavaPlugin
import org.slf4j.LoggerFactory
import top.zient.haproxyreduce.api.HAProxyReduceAPIImpl
import top.zient.haproxyreduce.common.Config
import top.zient.haproxyreduce.common.ChannelActivationInterceptor
import top.zient.haproxyreduce.common.LogMessages
import top.zient.haproxyreduce.common.MetricsId
import top.zient.haproxyreduce.common.ProxyAccessControl
import java.lang.reflect.Field
import java.nio.file.Files

class PaperMain : JavaPlugin() {
    private val log = LoggerFactory.getLogger("HAProxyReduce")
    private lateinit var api: HAProxyReduceAPIImpl
    private var commands: PaperCommands? = null
    private var handlerField: Field? = null
    private var injectorInitializer: ChannelInboundHandler? = null
    private var originalHandler: ChannelInboundHandler? = null
    private var injectedHandler: ChannelInboundHandler? = null

    override fun onEnable() {
        try {
            val serverType = detectServerType()
            check(serverType != "Unknown") { "仅支持 Paper 和 Folia" }
            check(isProxyProtocolEnabled()) { "请在 paper-global.yml 中启用 proxies.proxy-protocol" }
            check(server.pluginManager.getPlugin("ProtocolLib")?.isEnabled == true) { "请安装并启用 ProtocolLib" }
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

    private fun isProxyProtocolEnabled(): Boolean = try {
        val type = Class.forName("io.papermc.paper.configuration.GlobalConfiguration")
        val global = type.getMethod("get").invoke(null)
        val proxies = type.getDeclaredField("proxies").apply { isAccessible = true }.get(global)
        proxies.javaClass.getDeclaredField("proxyProtocol").apply { isAccessible = true }.getBoolean(proxies)
    } catch (e: ReflectiveOperationException) {
        log.warn(LogMessages.PROXY_PROTOCOL_DETECTION_FAILED, e)
        // 使用 YAML 结构读取，避免注释或其他同名配置造成误判。
        val root = dataFolder.toPath().toAbsolutePath().parent.parent.resolve("config")
        listOf("paper-global.yml", "folia-global.yml").any { name ->
            val path = root.resolve(name)
            if (!Files.exists(path)) false else {
                val yaml = org.yaml.snakeyaml.Yaml(org.yaml.snakeyaml.constructor.SafeConstructor(org.yaml.snakeyaml.LoaderOptions()))
                val values = Files.newBufferedReader(path).use { yaml.load<Map<*, *>>(it) }
                (values?.get("proxies") as? Map<*, *>)?.get("proxy-protocol") == true
            }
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

    private fun inject() {
        val managerType = Class.forName("com.comphenix.protocol.injector.netty.manager.NetworkManagerInjector")
        val initializerType = Class.forName("com.comphenix.protocol.injector.netty.manager.InjectionChannelInitializer")
        val protocolManager = ProtocolLibrary.getProtocolManager()
        val managerField = FuzzyReflection.fromObject(protocolManager, true).getFieldByType("networkManagerInjector", managerType)
        managerField.isAccessible = true
        val manager = managerField.get(protocolManager)
        val initializerField = FuzzyReflection.fromClass(managerType, true).getFieldByType("pipelineInjectorHandler", initializerType)
        initializerField.isAccessible = true
        val initializer = initializerField.get(manager) as ChannelInboundHandler
        val field = FuzzyReflection.fromClass(initializerType, true).getFieldByType("handler", ChannelInboundHandler::class.java)
        field.isAccessible = true
        val original = field.get(initializer) as ChannelInboundHandler
        val replacement = ChannelActivationInterceptor(original, ::doInject)
        handlerField = field
        injectorInitializer = initializer
        originalHandler = original
        injectedHandler = replacement
        field.set(initializer, replacement)
        log.info(LogMessages.CHANNEL_INJECTION_SUCCESS)
    }

    private fun doInject(channel: Channel) {
        if (!channel.eventLoop().inEventLoop()) {
            channel.eventLoop().execute { doInject(channel) }
            return
        }
        if (!channel.isOpen || channel.pipeline().get("haproxy-detector") != null) return
        try {
            val pipeline = channel.pipeline()
            val detector = PaperDetectorHandler(log, api::getConfig)
            val decoder = pipeline.get(HAProxyMessageDecoder::class.java)
            if (decoder != null) pipeline.replace(decoder, "haproxy-detector", detector)
            else if (pipeline.get("timeout") != null) pipeline.addAfter("timeout", "haproxy-detector", detector)
            else pipeline.addFirst("haproxy-detector", detector)
        } catch (e: Exception) {
            log.warn(LogMessages.CHANNEL_INJECTION_FAILED, e)
            channel.close()
        }
    }

    private fun uninject() {
        try {
            val field = handlerField
            val initializer = injectorInitializer
            if (field != null && initializer != null && field.get(initializer) === injectedHandler) {
                field.set(initializer, originalHandler)
            }
        } catch (e: Exception) {
            log.warn("恢复 Paper 通道处理器失败", e)
        } finally {
            handlerField = null
            injectorInitializer = null
            originalHandler = null
            injectedHandler = null
        }
    }

    override fun onDisable() {
        uninject()
        commands?.close()
        commands = null
        if (::api.isInitialized) HAProxyReduceAPIImpl.destroy()
        log.info(LogMessages.PLUGIN_DISABLED)
    }

    companion object {
        fun getNetworkManager(pipeline: ChannelPipeline): ChannelHandler? =
            pipeline.get("packet_handler") ?: pipeline.get("network_manager")
    }
}
