package top.zient.haproxyreduce.common

/**
 * PacketEvents 钩子封装：复用 PE 插件已创建的 API 实例，注册 UserConnectEvent 监听。
 *
 * 前提（由平台描述文件保证加载顺序）：
 * - Paper/Folia：plugin.yml `depend: [packetevents]`，PE 已 onEnable；
 * - Velocity：velocity-plugin.json required 依赖 packetevents。
 *
 * 本类不调用 PacketEvents.init()/load()（那是 PE 插件自身的职责）；只消费其公开 API。
 */
object PEHook {
    /**
     * 注册连接钩子；每个新连接在 channel init 期（任何数据到达前）回调 [onConnect]，
     * 实现 addFirst 注入 detector。返回 PacketListenerCommon 供卸载时注销。
     */
    fun registerUserConnect(onConnect: (io.netty.channel.Channel) -> Unit): com.github.retrooper.packetevents.event.PacketListenerCommon {
        val api = com.github.retrooper.packetevents.PacketEvents.getAPI()
        val listener = object : com.github.retrooper.packetevents.event.PacketListenerAbstract(
            com.github.retrooper.packetevents.event.PacketListenerPriority.HIGHEST
        ) {
            override fun onUserConnect(event: com.github.retrooper.packetevents.event.UserConnectEvent) {
                val channel = event.user.getChannel() as? io.netty.channel.Channel ?: return
                onConnect(channel)
            }
        }
        return api.getEventManager().registerListener(listener)
    }

    /** 注销连接钩子（onDisable 时调用）。 */
    fun unregister(listener: com.github.retrooper.packetevents.event.PacketListenerCommon) {
        com.github.retrooper.packetevents.PacketEvents.getAPI().getEventManager().unregisterListener(listener)
    }
}
