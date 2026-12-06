package com.bigfish.dshpet.tts

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `TtsClient` 的**线程纪律**（`dsh280`）。
 *
 * 真因：`onServiceConnected` 跑在**主线程**，里面同步调 `service.engineName()`；
 * `:tts` 侧 `engineName()` → `engineOrCreate()` 会现场创建 vits 引擎（真机 10 秒）
 * ⇒ 主线程被 binder 卡死 ⇒ ANR（dropbox `Input dispatching timed out`）。
 *
 * 规矩：**回调里一次 binder 调用都不做**；其它调用必须在 `Dispatchers.IO` 里。
 */
class TtsClientThreadingTest {

    private fun source(relative: String): String {
        val candidates = listOf(
            "src/main/java/com/bigfish/dshpet/$relative",
            "app/src/main/java/com/bigfish/dshpet/$relative",
        )
        val file = candidates.map { File(it) }.firstOrNull { it.isFile }
            ?: error("找不到 $relative（cwd=${File(".").absolutePath}）")
        return file.readText(Charsets.UTF_8)
    }

    @Test
    fun theServiceConnectedCallbackNeverTouchesTheBinder() {
        val text = source("tts/TtsClient.kt")
        val body = text.substringAfter("override fun onServiceConnected(")
            .substringBefore("override fun onServiceDisconnected(")
        assertFalse(
            "回调在主线程，任何 service?.* 远程调用都可能等建引擎（10s ⇒ ANR）",
            body.contains("service?."),
        )
        assertTrue("必须保留 binder 赋值", body.contains("ITtsService.Stub.asInterface(binder)"))
        assertTrue(
            "注释要写清为什么禁止（否则下一任会顺手加回来）",
            body.contains("禁止任何 binder 调用") && body.contains("ANR"),
        )
    }

    @Test
    fun everyRemoteCallIsWrappedInIoDispatcher() {
        val text = source("tts/TtsClient.kt")
        // 逐个 suspend 函数检查：出现 `service?.` 的函数里必须有 withContext(Dispatchers.IO)。
        val functions = text.split("suspend fun ").drop(1)
        for (fn in functions) {
            val head = fn.substringBefore("\n}")
            if (!head.contains("service?.")) continue
            assertTrue(
                "suspend fun ${fn.take(40).replace('\n', ' ')} 的远程调用必须在 IO 线程",
                head.contains("withContext(Dispatchers.IO)"),
            )
        }
    }
}
