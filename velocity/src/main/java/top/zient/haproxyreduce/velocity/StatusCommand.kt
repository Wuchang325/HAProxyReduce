package top.zient.haproxyreduce.velocity

import com.velocitypowered.api.command.SimpleCommand
import com.velocitypowered.api.command.SimpleCommand.Invocation
import net.kyori.adventure.text.Component
import top.zient.haproxyreduce.common.CommandService

class StatusCommand : SimpleCommand {
    override fun hasPermission(invocation: Invocation): Boolean =
        invocation.source().hasPermission(CommandService.permission(CommandService.STATUS))

    override fun execute(invocation: Invocation) {
        if (hasPermission(invocation)) invocation.source().sendMessage(Component.text(CommandService.execute(CommandService.STATUS)))
    }
}
