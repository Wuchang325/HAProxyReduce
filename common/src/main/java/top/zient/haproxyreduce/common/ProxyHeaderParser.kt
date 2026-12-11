package top.zient.haproxyreduce.common

import io.netty.buffer.ByteBuf
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

/** 解析成功的 PROXY 头（v1/v2 统一表示）。 */
data class ParsedProxyHeader(
    val version: ProxyVersion,
    val command: ProxyCommand,
    val sourceAddress: String,
    val sourcePort: Int,
    val destinationAddress: String,
    val destinationPort: Int
)

enum class ProxyVersion { V1, V2 }
enum class ProxyCommand { PROXY, LOCAL }

/**
 * PROXY 协议 v1/v2 内联解析器。
 *
 * 设计依据（spike 实测）：detector 位于 pipeline index 0，addAfter 的下游 decoder 产物不会上行，
 * 因此必须在本 handler 内完成解析并剥头。解析成功返回头信息并给出头部长度；调用方负责
 * skipBytes 剥离与后续字节透传。
 *
 * 输入约定：buf 从 readerIndex 开始恰好是候选头部（前缀已由调用方校验）。
 */
object ProxyHeaderParser {

    sealed class Result {
        /** 头部完整且合法。headerLength 为含尾随 \r\n（v1）或变长地址块（v2）的总字节数。 */
        data class Ok(val header: ParsedProxyHeader, val headerLength: Int) : Result()

        /** 前缀匹配但字节不足，需要等待更多输入。 */
        object NeedMore : Result()

        /** 结构非法（长度溢出、地址不合法、命令/协议字段未知等）。 */
        data class Malformed(val reason: String) : Result()
    }

    private val V2_SIGNATURE = byteArrayOf(13, 10, 13, 10, 0, 13, 10, 81, 85, 73, 84, 10)

    /**
     * buf 从 readerIndex 起是否与 v2 签名前缀匹配（部分匹配语义：可读字节逐字节等于签名前缀）。
     * 分片到达的 v2 头（首段可能只有 4 字节 \r\n\r\n）依赖本判断进入等待，与 v1 前缀等待一致。
     */
    fun isV2(input: ByteBuf): Boolean {
        val size = minOf(input.readableBytes(), V2_SIGNATURE.size)
        for (i in 0 until size) {
            if (input.getByte(input.readerIndex() + i) != V2_SIGNATURE[i]) return false
        }
        return true
    }

    fun parseV1(input: ByteBuf): Result {
        // 头部以 \r\n 结尾；扫描上限 107 字节（v1 规范最大 106 + \r\n）。
        val maxScan = minOf(input.readableBytes(), 107)
        var lineEnd = -1
        for (i in 0 until maxScan - 1) {
            if (input.getByte(input.readerIndex() + i) == 13.toByte() &&
                input.getByte(input.readerIndex() + i + 1) == 10.toByte()
            ) {
                lineEnd = i
                break
            }
        }
        if (lineEnd == -1) {
            return if (input.readableBytes() >= 107) Result.Malformed("v1 头部超过 107 字节未找到行结束")
            else Result.NeedMore
        }
        val headerLength = lineEnd + 2
        val text = input.toString(input.readerIndex(), lineEnd, Charsets.US_ASCII)
        // "PROXY " 前缀已由调用方校验；解析剩余字段。
        val fields = text.split(" ")
        if (fields.size != 6) return Result.Malformed("v1 字段数错误: ${fields.size}")
        val keyword = fields[0]
        val proto = fields[1]
        val src = fields[2]
        val dst = fields[3]
        val srcPort = parsePort(fields[4]) ?: return Result.Malformed("v1 源端口非法: ${fields[4]}")
        val dstPort = parsePort(fields[5]) ?: return Result.Malformed("v1 目标端口非法: ${fields[5]}")
        if (keyword != "PROXY") return Result.Malformed("v1 关键字错误: $keyword")
        if (proto !in setOf("TCP4", "TCP6")) return Result.Malformed("v1 协议不支持: $proto")
        if (!isValidLiteralAddress(proto, src)) return Result.Malformed("v1 源地址非法: $src")
        if (!isValidLiteralAddress(proto, dst)) return Result.Malformed("v1 目标地址非法: $dst")
        return Result.Ok(
            ParsedProxyHeader(
                ProxyVersion.V1, ProxyCommand.PROXY,
                src, srcPort, dst, dstPort
            ),
            headerLength
        )
    }

    fun parseV2(input: ByteBuf): Result {
        if (input.readableBytes() < 16) return Result.NeedMore
        val verCmd = input.getByte(input.readerIndex() + 12).toInt() and 0xFF
        val famProto = input.getByte(input.readerIndex() + 13).toInt() and 0xFF
        val len = ((input.getByte(input.readerIndex() + 14).toInt() and 0xFF) shl 8) or
            (input.getByte(input.readerIndex() + 15).toInt() and 0xFF)
        if ((verCmd shr 4) != 2) return Result.Malformed("v2 版本号错误: ${verCmd shr 4}")
        val command = when (verCmd and 0x0F) {
            0 -> ProxyCommand.LOCAL
            1 -> ProxyCommand.PROXY
            else -> return Result.Malformed("v2 命令未知: ${verCmd and 0x0F}")
        }
        val headerLength = 16 + len
        if (input.readableBytes() < headerLength) return Result.NeedMore
        if (len > 536 - 16) return Result.Malformed("v2 地址块超长: $len")

        val family = famProto shr 4
        val proto = famProto and 0x0F

        if (command == ProxyCommand.LOCAL || family == 0x00) {
            // LOCAL 命令或 UNSPEC：地址块无意义，仍需跳过 len 字节。
            return Result.Ok(
                ParsedProxyHeader(ProxyVersion.V2, command, "", 0, "", 0),
                headerLength
            )
        }
        val base = input.readerIndex() + 16
        val parsed = when (family) {
            0x1 -> { // AF_INET（proto 低 4 位：1=STREAM，2=DGRAM）
                if (len < 12) return Result.Malformed("v2 IPv4 地址块不足: $len")
                val src = address(input, base + 0, 4) ?: return Result.Malformed("v2 源 IPv4 非法")
                val dst = address(input, base + 4, 4) ?: return Result.Malformed("v2 目标 IPv4 非法")
                val srcPort = port(input, base + 8)
                val dstPort = port(input, base + 10)
                ParsedProxyHeader(ProxyVersion.V2, command, src.hostAddress, srcPort, dst.hostAddress, dstPort)
            }
            0x2 -> { // AF_INET6
                if (len < 36) return Result.Malformed("v2 IPv6 地址块不足: $len")
                val src = address(input, base + 0, 16) ?: return Result.Malformed("v2 源 IPv6 非法")
                val dst = address(input, base + 16, 16) ?: return Result.Malformed("v2 目标 IPv6 非法")
                val srcPort = port(input, base + 32)
                val dstPort = port(input, base + 34)
                ParsedProxyHeader(ProxyVersion.V2, command, src.hostAddress, srcPort, dst.hostAddress, dstPort)
            }
            0x3, 0x4 -> { // AF_UNIX / 未分配
                ParsedProxyHeader(ProxyVersion.V2, command, "", 0, "", 0)
            }
            else -> return Result.Malformed("v2 地址族未知: 0x${family.toString(16)}")
        }
        return Result.Ok(parsed, headerLength)
    }

    private fun address(input: ByteBuf, offset: Int, size: Int): InetAddress? = try {
        val bytes = ByteArray(size)
        input.getBytes(offset, bytes)
        InetAddress.getByAddress(bytes)
    } catch (_: Exception) {
        null
    }

    private fun port(input: ByteBuf, offset: Int): Int =
        ((input.getByte(offset).toInt() and 0xFF) shl 8) or (input.getByte(offset + 1).toInt() and 0xFF)

    private fun parsePort(raw: String): Int? = raw.toIntOrNull()?.takeIf { it in 0..65535 }

    private fun isValidLiteralAddress(proto: String, address: String): Boolean = try {
        val parsed = InetAddress.getByName(address)
        when (proto) {
            "TCP4" -> parsed is Inet4Address
            "TCP6" -> parsed is Inet6Address
            else -> false
        }
    } catch (_: Exception) {
        false
    }
}
