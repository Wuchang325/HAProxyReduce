package top.zient.haproxyreduce.paper

import org.bukkit.command.Command
import org.bukkit.command.CommandSender
import org.bukkit.command.PluginIdentifiableCommand
import org.bukkit.plugin.Plugin
import top.zient.haproxyreduce.common.CommandService

/** Paper 插件的描述文件不注册 commands，直接使用平台 CommandMap。 */
class PaperCommands(private val plugin: PaperMain) : AutoCloseable {
    private val commands = listOf(CommandService.RELOAD, CommandService.STATUS).map { name ->
        object : Command(name), PluginIdentifiableCommand {
            init {
                permission = CommandService.permission(name)
                description = if (name == CommandService.RELOAD) "重载 HAProxyReduce 配置" else "查看 HAProxyReduce 状态"
                usage = "/$name"
            }
            override fun getPlugin(): Plugin = this@PaperCommands.plugin
            override fun execute(sender: CommandSender, commandLabel: String, args: Array<String>): Boolean {
                if (testPermission(sender)) sender.sendMessage(CommandService.execute(name))
                return true
            }
        }
    }

    fun register() {
        commands.forEach { plugin.server.commandMap.register("haproxyreduce", it) }
    }

    override fun close() {
        val map = plugin.server.commandMap
        map.knownCommands.entries.removeIf { it.value in commands }
        commands.forEach { it.unregister(map) }
    }
}
