package top.zient.haproxyreduce.common

import org.slf4j.Logger
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** 自动检查只调用统一重载入口；失败时保留文件标记，下一次继续尝试。 */
class ConfigHotReloader(
    private val configPath: Path,
    private val logger: Logger,
    private val reload: () -> Boolean
) : AutoCloseable {
    private val executor = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "HAProxyReduce-Config-Reloader").apply { isDaemon = true }
    }
    private var task: ScheduledFuture<*>? = null
    private var settings: Config.HotReloadConfig? = null
    @Volatile private var lastFingerprint: String? = null

    @Synchronized
    fun start(config: Config) {
        check(!executor.isShutdown) { "配置热重载器已关闭" }
        if (settings == config.hotReload) return
        task?.cancel(false)
        settings = config.hotReload
        // 不在 start 时预记指纹：首个检查周期会与 null 比对，启动前写入的改动也能被发现。
        task = if (config.hotReload.enabled) {
            val interval = config.hotReload.checkInterval.toLong()
            executor.scheduleWithFixedDelay({ checkNow() }, interval, interval, TimeUnit.SECONDS)
        } else null
        if (config.hotReload.enabled) logger.info(LogMessages.HOT_RELOAD_ENABLED, config.hotReload.checkInterval)
        else logger.info(LogMessages.HOT_RELOAD_DISABLED)
    }

    fun markReloaded(fingerprint: String = Config.fingerprint(configPath)) {
        lastFingerprint = fingerprint
    }

    fun checkNow(): Boolean = try {
        if (!Files.exists(configPath)) {
            logger.warn(LogMessages.CONFIG_FILE_NOT_EXISTS, configPath)
            false
        } else {
            val fingerprint = Config.fingerprint(configPath)
            if (fingerprint != lastFingerprint && reload()) {
                lastFingerprint = fingerprint
                true
            } else false
        }
    } catch (e: Exception) {
        logger.error(LogMessages.CONFIG_RELOAD_FAILED, e)
        false
    }

    @Synchronized
    fun stop() {
        task?.cancel(false)
        task = null
        executor.shutdownNow()
    }

    override fun close() = stop()
}
