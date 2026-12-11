package top.zient.haproxyreduce.common

import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.HexFormat

data class Config(
    val whitelist: WhitelistConfig = WhitelistConfig(),
    val blacklist: BlacklistConfig = BlacklistConfig(),
    val logging: LoggingConfig = LoggingConfig(),
    val connectionTracker: ConnectionTrackerConfig = ConnectionTrackerConfig(),
    val hotReload: HotReloadConfig = HotReloadConfig()
) {
    data class WhitelistConfig(
        val mode: WhitelistMode = WhitelistMode.EMPTY_DENY_ALL,
        val ips: List<String> = listOf("127.0.0.0/8", "::1/128"),
        /** 外部名单文件（相对于配置目录），每行一条 IP/CIDR/域名，# 注释；加载时合并进 ips。 */
        val files: List<String> = emptyList()
    )
    data class BlacklistConfig(val enabled: Boolean = false, val ips: List<String> = emptyList())
    data class LoggingConfig(val debug: Boolean = false, val warnOnce: Boolean = true)
    /** 清理间隔为分钟，连接超时为秒。 */
    data class ConnectionTrackerConfig(val cleanupInterval: Int = 5, val timeout: Int = 30)
    /** 检查间隔为秒。 */
    data class HotReloadConfig(val enabled: Boolean = true, val checkInterval: Int = 30)
    enum class WhitelistMode { EMPTY_DENY_ALL, EMPTY_ALLOW_ALL, SOFT_FALLBACK, DISABLED }

    fun validate() {
        require(connectionTracker.cleanupInterval > 0) { "connection-tracker.cleanup-interval 必须大于 0" }
        require(connectionTracker.timeout > 0) { "connection-tracker.timeout 必须大于 0" }
        require(hotReload.checkInterval > 0) { "hot-reload.check-interval 必须大于 0" }
    }

    fun save(path: Path): String {
        val values = linkedMapOf(
            "whitelist" to mapOf(
                "mode" to whitelist.mode.name,
                "ips" to whitelist.ips,
                // 仅在用户配置了外部文件时写出，避免默认配置携带空键。
                "files" to whitelist.files
            ),
            "blacklist" to mapOf("enabled" to blacklist.enabled, "ips" to blacklist.ips),
            "logging" to mapOf("debug" to logging.debug, "warn-once" to logging.warnOnce),
            "connection-tracker" to mapOf("cleanup-interval" to connectionTracker.cleanupInterval, "timeout" to connectionTracker.timeout),
            "hot-reload" to mapOf("enabled" to hotReload.enabled, "check-interval" to hotReload.checkInterval)
        )
        val content = Yaml().dump(values)
        writeAtomically(path, content)
        return fingerprint(content.toByteArray(StandardCharsets.UTF_8))
    }

    companion object {
        internal fun fingerprint(path: Path): String = fingerprint(Files.readAllBytes(path))

        private fun fingerprint(bytes: ByteArray): String =
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

        @JvmStatic
        fun load(path: Path): Config {
            Files.createDirectories(path.toAbsolutePath().parent)
            if (!Files.exists(path)) writeAtomically(path, DEFAULT_CONFIG)
            return try {
                val options = LoaderOptions().apply { isAllowDuplicateKeys = false }
                val yaml = Yaml(SafeConstructor(options))
                val values: Any? = Files.newBufferedReader(path, StandardCharsets.UTF_8).use { yaml.load<Any>(it) }
                parseConfig(values, path).also { it.validate() }
            } catch (e: Exception) {
                throw IOException("无法加载配置文件: ${e.message}", e)
            }
        }

        /**
         * 解析 whitelist.files 引用的外部名单文件，把每行条目合并进白名单。
         * 相对路径基于配置文件所在目录解析；文件缺失按无效配置处理（沿用保留旧配置的重载语义）。
         */
        private fun parseConfig(value: Any?, configPath: Path): Config {
            val parsed = parseConfigSections(value)
            if (parsed.whitelist.files.isEmpty()) return parsed
            val baseDir = configPath.toAbsolutePath().parent
            val fromFiles = parsed.whitelist.files.flatMap { file ->
                val target = baseDir.resolve(file).normalize()
                require(Files.exists(target)) { "whitelist.files 引用的文件不存在: $file" }
                Files.newBufferedReader(target, StandardCharsets.UTF_8).useLines { lines ->
                    lines.map { it.substringBefore('#').trim() }
                        .filter { it.isNotEmpty() }
                        .toList()
                }
            }
            return parsed.copy(whitelist = parsed.whitelist.copy(ips = parsed.whitelist.ips + fromFiles))
        }

        private fun writeAtomically(path: Path, content: String) {
            val absolute = path.toAbsolutePath()
            Files.createDirectories(absolute.parent)
            val temporary = Files.createTempFile(absolute.parent, ".haproxyreduce-", ".tmp")
            try {
                Files.writeString(temporary, content, StandardCharsets.UTF_8)
                try {
                    Files.move(temporary, absolute, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(temporary, absolute, StandardCopyOption.REPLACE_EXISTING)
                }
            } finally {
                Files.deleteIfExists(temporary)
            }
        }

        private fun parseConfigSections(value: Any?): Config {
            val root = section(value, "配置根节点")
            val whitelist = section(root["whitelist"], "whitelist")
            val blacklist = section(root["blacklist"], "blacklist")
            val logging = section(root["logging"], "logging")
            val tracker = section(root.alias("connection-tracker", "connectionTracker"), "connection-tracker")
            val hotReload = section(root.alias("hot-reload", "hotReload"), "hot-reload")
            val mode = whitelist["mode"]?.let {
                require(it is String) { "whitelist.mode 必须为字符串" }
                WhitelistMode.valueOf(it.uppercase())
            } ?: WhitelistMode.EMPTY_DENY_ALL
            return Config(
                WhitelistConfig(
                    mode,
                    whitelist.strings("ips", listOf("127.0.0.0/8", "::1/128")),
                    whitelist.strings("files", emptyList())
                ),
                BlacklistConfig(blacklist.boolean("enabled", false), blacklist.strings("ips", emptyList())),
                LoggingConfig(logging.boolean("debug", false), logging.boolean("warn-once", true, "warnOnce")),
                ConnectionTrackerConfig(tracker.integer("cleanup-interval", 5, "cleanupInterval"), tracker.integer("timeout", 30)),
                HotReloadConfig(hotReload.boolean("enabled", true), hotReload.integer("check-interval", 30, "checkInterval"))
            )
        }

        private fun section(value: Any?, key: String): Map<*, *> {
            if (value == null) return emptyMap<Any, Any>()
            require(value is Map<*, *>) { "$key 必须为映射" }
            return value
        }

        private fun Map<*, *>.alias(key: String, legacy: String = key): Any? {
            require(key == legacy || !containsKey(key) || !containsKey(legacy)) { "$key 与 $legacy 不能同时配置" }
            return if (containsKey(key)) get(key) else get(legacy)
        }

        private fun Map<*, *>.boolean(key: String, default: Boolean, legacy: String = key): Boolean {
            val value = alias(key, legacy) ?: return default
            require(value is Boolean) { "$key 必须为布尔值" }
            return value
        }

        private fun Map<*, *>.integer(key: String, default: Int, legacy: String = key): Int {
            val value = alias(key, legacy) ?: return default
            require(value is Int) { "$key 必须为整数" }
            return value
        }

        private fun Map<*, *>.strings(key: String, default: List<String>): List<String> {
            val value = get(key) ?: return default
            require(value is List<*> && value.all { it is String }) { "$key 必须为字符串列表" }
            return value.map { it as String }
        }

        private val DEFAULT_CONFIG = """
            # HAProxyReduce：普通直连不受黑白名单限制；规则用于信任代理的 PROXY 头。
            whitelist:
              # EMPTY_DENY_ALL / EMPTY_ALLOW_ALL / SOFT_FALLBACK / DISABLED
              # 前两种模式的非空列表均只信任列表中的代理。
              # SOFT_FALLBACK：名单外发来的 PROXY 头不断连，降级为普通直连处理。
              mode: EMPTY_DENY_ALL
              ips:
                - "127.0.0.0/8"
                - "::1/128"
              # 外部名单文件（相对本配置目录），每行一条 IP/CIDR/域名，# 后为注释；
              # 加载与热重载时合并进白名单，不回写本文件。删除 files 键即可停用。
              files: []
            blacklist:
              # 优先于白名单；非信任来源发送 PROXY 头时关闭连接。
              enabled: false
              ips: []
            logging:
              debug: false
              warn-once: true
            connection-tracker:
              # 清理间隔（分钟），待处理连接超时（秒）
              cleanup-interval: 5
              timeout: 30
            hot-reload:
              enabled: true
              # 检查间隔（秒）；启用状态和间隔可通过手动重载更新。
              check-interval: 30
        """.trimIndent() + "\n"
    }
}
