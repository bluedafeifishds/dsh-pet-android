package com.bigfish.dshpet.pool

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `TtsQueue` 进程级忙碌标记的回归锁（dsh173）。
 *
 * ## 背景一：为什么要有进程级标记
 *
 * `PhraseEditorPage` 与 `SubPages` 各自 `remember { TtsQueue(...) }` 建了**两个实例**，
 * 原先的守卫 `private val running = AtomicInteger(0)` 是**实例字段** —— 批量那个置了 1，
 * 单条这个仍是 0，于是两个合成任务并发进 `:tts`。用户看到「进程会一直在跑」。
 *
 * ## 背景二：为什么 `end()` 必须幂等 + 必须走 finally
 *
 * `cancelAll()` 会调一次 `end()`，收尾 `finally` 里又会调一次 —— **重复调用必须安全**。
 * 若 `end()` 写成自减，一次取消会把计数减两次（-1），之后 `tryBegin()` 永远失败
 * ⇒ **单条赋音按钮永久变灰**，比原 bug 更难查。
 *
 * 另外每条任务都包了 try/catch 保证落到终态：如果某条任务抛异常但没记账，
 * 收尾的 `while (finished < items.size)` 会变成死循环，`end()` 永远不执行。
 */
class TtsQueueGuardTest {

    @Test
    fun `begin takes the guard once and second begin is refused`() {
        TtsQueue.end() // 确保干净起点
        assertTrue("第一次应该抢到", TtsQueue.tryBegin())
        assertTrue("busy 应变为 true", TtsQueue.busy.value)
        assertFalse("第二次必须被拒（这就是修并发的核心）", TtsQueue.tryBegin())
        TtsQueue.end()
    }

    @Test
    fun `end is idempotent`() {
        TtsQueue.end()
        assertTrue(TtsQueue.tryBegin())
        // 模拟「cancelAll 调一次 + 收尾 finally 又调一次」以及更多次。
        TtsQueue.end()
        TtsQueue.end()
        TtsQueue.end()
        assertFalse("重复 end 后 busy 必须是 false", TtsQueue.busy.value)
        assertTrue("重复 end 后必须还能重新抢到（否则按钮永久灰）", TtsQueue.tryBegin())
        TtsQueue.end()
    }

    @Test
    fun `end without begin leaves guard free`() {
        TtsQueue.end()
        TtsQueue.end()
        assertFalse(TtsQueue.busy.value)
        assertTrue(TtsQueue.tryBegin())
        TtsQueue.end()
    }
}
