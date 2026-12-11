package top.zient.haproxyreduce.common

import io.netty.channel.Channel
import io.netty.channel.ChannelHandler
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInboundHandler
import io.netty.channel.ChannelInboundHandlerAdapter

/** 原处理器仍负责平台初始化，后续注入在其完成之后执行。 */
@ChannelHandler.Sharable
class ChannelActivationInterceptor(
    private val original: ChannelInboundHandler,
    private val initialize: (Channel) -> Unit
) : ChannelInboundHandlerAdapter() {
    override fun channelActive(ctx: ChannelHandlerContext) {
        val pipeline = ctx.pipeline()
        pipeline.replace(this, ctx.name(), original)
        // replace 后必须使用新 context，旧 context 会再次转发到 original。
        original.channelActive(pipeline.context(original))
        initialize(ctx.channel())
    }
}
