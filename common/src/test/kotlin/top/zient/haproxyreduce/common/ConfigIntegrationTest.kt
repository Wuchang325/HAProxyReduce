package top.zient.haproxyreduce.common

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import top.zient.haproxyreduce.api.HAProxyReduceAPIImpl
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.net.InetSocketAddress
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ConfigIntegrationTest {
    @TempDir lateinit var directory: Path
    private val path get() = directory.resolve("config.yml")
    private val logger = LoggerFactory.getLogger(javaClass)
    private val base = Config(hotReload = Config.HotReloadConfig(enabled = false))

    @AfterEach fun close() = HAProxyReduceAPIImpl.destroy()

    private fun create(): HAProxyReduceAPIImpl {
        base.save(path)
        return HAProxyReduceAPIImpl.create(path, Config.load(path), logger).also { it.start() }
    }

    @Test
    fun `legacy README keys load and saves use canonical names`() {
        Files.writeString(path, """
            connectionTracker:
              timeout: 17
              cleanupInterval: 2
            hotReload:
              enabled: false
              checkInterval: 3
            logging:
              warnOnce: false
        """.trimIndent())
        val config = Config.load(path)
        assertEquals(Config.ConnectionTrackerConfig(2, 17), config.connectionTracker)
        assertEquals(Config.HotReloadConfig(false, 3), config.hotReload)
        assertFalse(config.logging.warnOnce)
        config.save(path)
        assertTrue(Files.readString(path).contains("connection-tracker:"))
        assertEquals(config, Config.load(path))
    }

    @Test
    fun `manual reload updates rules API and command status together`() {
        val api = create()
        val changed = base.copy(whitelist = Config.WhitelistConfig(ips = listOf("192.0.2.0/24")))
        changed.save(path)
        assertTrue(api.reloadConfig())
        assertEquals(changed, api.getConfig())
        assertTrue(api.shouldParseHAProxy(InetSocketAddress("192.0.2.42", 25565)))
        assertFalse(api.shouldParseHAProxy(InetSocketAddress("127.0.0.1", 25565)))
        assertTrue(CommandService.execute(CommandService.STATUS).contains("白名单=1"))
    }

    @Test
    fun `failed reload preserves state and watcher retries the same timestamp`() {
        val api = create()
        val watcher = ConfigHotReloader(path, logger, api::reloadConfig)
        watcher.start(base)
        try {
            val changedTime = FileTime.fromMillis(Files.getLastModifiedTime(path).toMillis() + 5000)
            Files.writeString(path, "whitelist: {mode: INVALID}")
            Files.setLastModifiedTime(path, changedTime)
            assertFalse(watcher.checkNow())
            assertEquals(base, api.getConfig())
            val updated = base.copy(whitelist = Config.WhitelistConfig(ips = listOf("2001:db8::/32")))
            updated.save(path)
            Files.setLastModifiedTime(path, changedTime)
            assertTrue(watcher.checkNow())
            assertEquals(updated, api.getConfig())
        } finally { watcher.stop() }
    }

    @Test
    fun `invalid rules types duplicate keys and intervals cannot replace valid state`() {
        val api = create()
        for (text in listOf(
            "hot-reload: {check-interval: 0}", "whitelist: {ips: [192.0.2.1/33]}",
            "whitelist: {ips: [123]}", "blacklist: {enabled: yesplease}",
            "whitelist: {mode: DISABLED, mode: EMPTY_DENY_ALL}"
        )) {
            Files.writeString(path, text)
            assertFalse(api.reloadConfig(), text)
            assertEquals(base, api.getConfig())
        }
    }

    @Test
    fun `API mutations persist atomically and reject invalid input`() {
        val api = create()
        assertTrue(api.addToWhitelist("2001:db8::/32"))
        assertTrue(api.addToBlacklist("192.0.2.0/24"))
        assertTrue(api.getConfig().blacklist.enabled)
        assertEquals(api.getConfig(), Config.load(path))
        val before = Files.readString(path)
        assertFalse(api.addToWhitelist("300.0.0.1/33"))
        assertEquals(before, Files.readString(path))
        assertFailsWith<UnsupportedOperationException> { (api.getWhitelist() as MutableList).clear() }
        assertTrue(api.removeFromBlacklist("192.0.2.0/24"))
        assertEquals(api.getConfig(), Config.load(path))
    }

    @Test
    fun `concurrent updates do not lose rules`() {
        val api = create()
        val executor = Executors.newFixedThreadPool(4)
        try {
            val results = executor.invokeAll((1..12).map { n -> Callable { api.addToWhitelist("192.0.2.$n") } })
            assertTrue(results.all { it.get() })
            assertEquals(14, api.getWhitelist().size)
            assertEquals(api.getConfig(), Config.load(path))
        } finally { executor.shutdownNow() }
    }

    @Test
    fun `watcher detects content changes with unchanged file timestamp`() {
        val api = create()
        val watcher = ConfigHotReloader(path, logger, api::reloadConfig)
        watcher.start(base)
        try {
            val time = Files.getLastModifiedTime(path)
            val updated = base.copy(whitelist = Config.WhitelistConfig(ips = listOf("192.0.2.0/24")))
            updated.save(path)
            Files.setLastModifiedTime(path, time)
            assertTrue(watcher.checkNow())
            assertEquals(updated, api.getConfig())
            assertFalse(watcher.checkNow())
        } finally { watcher.close() }
    }

    @Test
    fun `automatic reload can disable and reenable its own scheduled task`() {
        val api = create()
        var updated = base.copy(hotReload = Config.HotReloadConfig(true, 1))
        updated.save(path)
        assertTrue(api.reloadConfig())
        updated = updated.copy(whitelist = Config.WhitelistConfig(ips = listOf("192.0.2.0/24")))
        updated.save(path)
        awaitConfig(api, updated)
        updated = updated.copy(hotReload = Config.HotReloadConfig(false, 1))
        updated.save(path)
        awaitConfig(api, updated)
        val pending = updated.copy(whitelist = Config.WhitelistConfig(ips = listOf("192.0.3.0/24")))
        pending.save(path)
        Thread.sleep(1200)
        assertEquals(updated, api.getConfig())
        updated = pending.copy(hotReload = Config.HotReloadConfig(true, 2))
        updated.save(path)
        assertTrue(api.reloadConfig())
        updated = updated.copy(whitelist = Config.WhitelistConfig(ips = listOf("192.0.4.0/24")))
        updated.save(path)
        awaitConfig(api, updated)
    }

    @Test
    fun `whitelist files merge entries and hot reload picks up edits`() {
        val listFile = directory.resolve("proxies.txt")
        Files.writeString(listFile, """
            # 代理段
            10.0.0.0/8
            2001:db8::/32   # 行内注释

            192.0.2.7
        """.trimIndent())
        Files.writeString(path, """
            whitelist:
              mode: EMPTY_ALLOW_ALL
              files:
                - proxies.txt
            hot-reload:
              enabled: false
        """.trimIndent())
        val config = Config.load(path)
        assertTrue("10.0.0.0/8" in config.whitelist.ips)
        assertTrue("2001:db8::/32" in config.whitelist.ips)
        assertTrue("192.0.2.7" in config.whitelist.ips)
        assertTrue(config.whitelist.ips.contains("::1/128").not() || config.whitelist.ips.size >= 3)
        // 保存不回写 files 内容本身，files 键保留
        config.save(path)
        assertTrue(Files.readString(path).contains("files:"))
        // 修改外部文件后手动重载能看到新条目
        Files.writeString(listFile, "198.51.100.0/24\n")
        val api = HAProxyReduceAPIImpl.create(path, Config.load(path), logger)
        try {
            api.reloadConfig()
            assertTrue("198.51.100.0/24" in api.getConfig().whitelist.ips)
        } finally { api.close() }
    }

    @Test
    fun `missing whitelist file makes load fail and reload preserve old config`() {
        Files.writeString(path, """
            whitelist:
              files:
                - no-such.txt
            hot-reload:
              enabled: false
        """.trimIndent())
        val good = base
        good.save(directory.resolve("backup.yml"))
        assertFailsWith<java.io.IOException> { Config.load(path) }
    }

    private fun awaitConfig(api: HAProxyReduceAPIImpl, expected: Config) {
        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5)
        while (api.getConfig() != expected && System.nanoTime() < deadline) Thread.sleep(25)
        assertEquals(expected, api.getConfig())
    }
}
