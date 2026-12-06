package com.bigfish.dshpet

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `dsh297`（193）：把「一帧读不到」和「素材真坏了」分开的判据（纯 JVM，可测）。
 *
 * 背景（用户 2026-12-02）：「切换内置形象和第三方形象之间来回快速切换」⇒ 桌宠消失 +
 * 「动画资源无法读取」。真机现场：进程活着、服务不在、无 crash 记录 ⇒ **服务自己 stopSelf 了**。
 * 链路：快速切换时 `FrameLoader` 读到暂时打不开的帧 ⇒ `decode()` 直接
 * `finishFailed(IllegalStateException("Unreadable animation frame"))` ⇒ 全局 `failures++`（只有
 * 解码成功才清零）⇒ 3 次 ⇒ `onFramesFailed` ⇒ `fail(assets_failed)` ⇒ 停服务。
 *
 * 新判据要同时满足两条相反的诉求：
 * - **切换期的瞬时 miss 绝不能杀服务**（几帧画不出来，用户只是卡一下）；
 * - **真坏包仍要报**（文件永久缺失 / 解码永久失败，宠物永远画不出来，不如明确报错）。
 *
 * 所以判据 = 同一 clip + 连续失败次数 + **时间窗**：
 * - 瞬时 burst（切换期间几十~几百毫秒内连续 miss）→ 不报；
 * - 持续跨过时间窗仍失败 → 报；
 * - 任意一帧解码成功 ⇒ 计数清零（切过去了就不该再怪旧 key）。
 */
class FrameFailurePolicyTest {

    /** ① 连续 3 次 `open`→null（切换期瞬时 miss）**不许**触发 failed。 */
    @Test
    fun threeTransientStaleFramesInABurstDoNotFail() {
        val policy = FrameFailurePolicy()
        val clip = "builtin#idle"
        assertFalse(policy.onFailure(clip, stale = true, nowMs = 0L))
        assertFalse(policy.onFailure(clip, stale = true, nowMs = 16L))
        assertFalse("3 次瞬时 miss 只是切换竞态，不能停服务",
            policy.onFailure(clip, stale = true, nowMs = 32L))
    }

    /** ② 文件永久缺失（stale 持续跨过时间窗）仍然要报 —— 否则宠物永远画不出来还不报错。 */
    @Test
    fun aPermanentlyMissingFrameStillFails() {
        val policy = FrameFailurePolicy()
        var now = 0L
        var fired = false
        // 模拟真机：缺帧的重试节奏约 5 次/秒（stale 退避 200ms）
        while (now <= 12_000L && !fired) {
            fired = policy.onFailure("builtin#walk", stale = true, nowMs = now)
            now += 200L
        }
        assertTrue("缺帧持续十几秒还不报，等于把真坏包吞掉", fired)
    }

    /** ③ 切换期间在途请求散落在**不同 clip** 上，不许把服务打死。 */
    @Test
    fun failuresAcrossDifferentClipsDuringASwitchDoNotFail() {
        val policy = FrameFailurePolicy()
        assertFalse(policy.onFailure("builtin#idle", stale = true, nowMs = 0L))
        assertFalse(policy.onFailure("self.baie.q#walk", stale = true, nowMs = 20L))
        assertFalse(policy.onFailure("builtin#turn", stale = true, nowMs = 40L))
        assertFalse("换形象时在途请求跨多个 clip，不是同一个 clip 坏了",
            policy.onFailure("self.baie.q#idle", stale = true, nowMs = 60L))
    }

    /** 中间只要有一帧解出来，失败计数就要清零（切换完成就不该再拿旧账算）。 */
    @Test
    fun aSuccessfulDecodeResetsTheCounter() {
        val policy = FrameFailurePolicy()
        policy.onFailure("builtin#idle", stale = false, nowMs = 0L)
        policy.onFailure("builtin#idle", stale = false, nowMs = 500L)
        policy.onDecoded()
        assertFalse("清零后重新计数", policy.onFailure("builtin#idle", stale = false, nowMs = 1000L))
        assertFalse(policy.onFailure("builtin#idle", stale = false, nowMs = 1100L))
    }

    /** 解码异常（文件在但解不出来）时间窗更短：1.5s 内跨过 3 次就报。 */
    @Test
    fun corruptFramesFailFasterThanStaleOnes() {
        val policy = FrameFailurePolicy()
        assertFalse(policy.onFailure("self.baie.q#click", stale = false, nowMs = 0L))
        assertFalse(policy.onFailure("self.baie.q#click", stale = false, nowMs = 600L))
        assertTrue("损坏的帧反复解不出来，1.5s 内就该报",
            policy.onFailure("self.baie.q#click", stale = false, nowMs = 1_600L))
    }

    // ---- 接线断言（判据写对了，还得真被用上）--------------------------------

    private fun src(path: String): String = listOf(
        "src/main/java/com/bigfish/dshpet/$path",
        "app/src/main/java/com/bigfish/dshpet/$path",
    ).map { File(it) }.firstOrNull { it.isFile }!!.readText(Charsets.UTF_8)

    @Test
    fun frameLoaderUsesThePolicyInsteadOfAGlobalCounter() {
        val loader = src("FrameLoader.kt")
        assertTrue("必须把失败交给 FrameFailurePolicy", loader.contains("failurePolicy.onFailure("))
        assertTrue("解出一帧要清零", loader.contains("failurePolicy.onDecoded()"))
        assertFalse("旧的全局 failures 计数不许回来", loader.contains("failures >= 3"))
        assertFalse("看完一帧就 return null 的老实现不许回来",
            loader.contains("?: return null") && loader.contains("private fun decodeStream("))
        assertTrue("open 返回 null 必须走 Stale（可重试），不是直接判失败",
            loader.contains("?: return Outcome.Stale"))
    }

    @Test
    fun everyCursorIsBoundToItsOwnRuntime() {
        val service = src("PetOverlayService.kt")
        assertTrue("建游标统一走 cursorFor(handle)", service.contains("private fun cursorFor(handle: PetHandle)"))
        assertTrue("attach 用 cursorFor", service.contains("surface.cursor = cursorFor(handle)"))
        assertTrue("热切用 cursorFor", service.contains("surface.cursor = cursorFor(surface.handle)"))
        // 只允许 cursorFor 内部那一处真正调 loader.cursor
        assertEquals(
            "除 cursorFor 外不许再直接拿某个 runtime 的 loader 建游标（那会把分身的 clip 打到母宠 loader 上）",
            1,
            Regex("loader\\.cursor\\(").findAll(service).count(),
        )
    }
}
