package com.bigfish.dshpet.plugin

import com.bigfish.dshpet.plugin.api.NetReply
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 199 / 0.18.12：宿主代发网络的**响应体上限**。
 *
 * 起因：`PluginHttp` 原来是 `inputStream.use { it.readBytes() }` —— 插件（不可信）能让宿主
 * 把任意大的响应一口气读进内存。这条测试钉住"超 2 MB ⇒ 明确失败，不 OOM、不返回半截 body"。
 *
 * ⚠️ 不用 `com.sun.net.httpserver`：Android 单测的编译类路径里没有它（实测 `Unresolved
 * reference 'sun'`）。裸 `ServerSocket` 手写一个最小 HTTP/1.1 响应即可，依赖面最小。
 */
class PluginHttpLimitTest {

    /** 起一个只应答一次的本地服务，返回它的端口。 */
    private fun serveOnce(body: ByteArray): Int {
        val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val port = server.localPort
        thread(isDaemon = true) {
            try {
                val socket: Socket = server.accept()
                socket.use {
                    // 读掉请求头（读到空行为止），否则某些平台下 HttpURLConnection 会等到超时。
                    val input = it.getInputStream()
                    var last4 = 0
                    while (true) {
                        val byte = input.read()
                        if (byte < 0) break
                        last4 = (last4 shl 8) or (byte and 0xFF)
                        if (last4 == 0x0D0A0D0A) break
                    }
                    val out = it.getOutputStream()
                    out.write(
                        (
                            "HTTP/1.1 200 OK\r\n" +
                                "Content-Type: text/plain\r\n" +
                                "Content-Length: ${body.size}\r\n" +
                                "Connection: close\r\n\r\n"
                            ).toByteArray(Charsets.US_ASCII),
                    )
                    out.write(body)
                    out.flush()
                }
            } catch (error: Throwable) {
                // 被测方提前断开（正是"超限就停"），这里吞掉即可。
            } finally {
                runCatching { server.close() }
            }
        }
        return port
    }

    @Test
    fun aResponseOverTwoMegabytesFailsCleanlyInsteadOfEatingMemory() {
        // 比上限多 200 KB
        val port = serveOnce(ByteArray(2 * 1024 * 1024 + 200 * 1024) { 'a'.code.toByte() })
        val reply = PluginHttp.fetch("http://127.0.0.1:$port/big")
        assertTrue("$reply", reply is NetReply.Failed)
        assertEquals("响应太大（超过 2 MB）", (reply as NetReply.Failed).reason)
    }

    @Test
    fun aNormalResponseStillWorks() {
        val port = serveOnce("hello".toByteArray())
        val reply = PluginHttp.fetch("http://127.0.0.1:$port/small")
        assertEquals("hello", (reply as NetReply.Ok).body)
    }
}
