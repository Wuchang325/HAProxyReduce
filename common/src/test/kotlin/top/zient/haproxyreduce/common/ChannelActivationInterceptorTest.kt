package top.zient.haproxyreduce.common

import io.netty.channel.ChannelHandler
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInboundHandlerAdapter
import io.netty.channel.embedded.EmbeddedChannel
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ChannelActivationInterceptorTest {
    @ChannelHandler.Sharable
    private class PlatformHandler(private val events: MutableList<String>) : ChannelInboundHandlerAdapter() {
        override fun channelActive(ctx: ChannelHandlerContext) {
            events.add("platform")
            ctx.fireChannelActive()
            ctx.pipeline().remove(this)
        }
    }

    @Test
    fun `original handler runs once before injection and wrapper can serve multiple channels`() {
        val events = mutableListOf<String>()
        val original = PlatformHandler(events)
        val wrapper = ChannelActivationInterceptor(original) { events.add("inject") }
        repeat(2) {
            val channel = EmbeddedChannel(wrapper)
            try {
                channel.checkException()
                assertNull(channel.pipeline().context(wrapper))
                assertNull(channel.pipeline().context(original))
            } finally { channel.finishAndReleaseAll() }
        }
        assertEquals(listOf("platform", "inject", "platform", "inject"), events)
    }
}
