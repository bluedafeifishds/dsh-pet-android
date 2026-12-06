package com.bigfish.dshpet

/**
 * 「一帧读不到」要不要升级成「整个形象的素材读不了」的判据（纯 Kotlin，可 JVM 单测）。
 *
 * ## 为什么要它（`dsh297`，用户 2026-12-02）
 *
 * 用户原话：「给我玩崩溃了，（和之前那个我提过但一直无法复现的bug问题的报错一样）出现方法是
 * 在切换内置形象和第三方形象之间来回快速切换。」—— 桌宠消失 + 提示「动画资源无法读取」。
 *
 * 真机现场（GT2 192）：进程还活着、**服务不在运行**、`exit-info` 里没有任何 crash/ANR
 * ⇒ 不是进程崩溃，是服务自己 `stopSelf()` 了。链路：
 * `FrameLoader.decode()` 拿到 null → `finishFailed(IllegalStateException("Unreadable animation frame"))`
 * → `failures++`（**只有解码成功才清零**）→ 3 次 → `onFramesFailed` → `fail(assets_failed)`
 * → Toast + 停服务。
 *
 * 快速来回切时，切的那一瞬间本来就会有"暂时打不开"的帧（源目录/缓存被换掉、在途请求作废），
 * 而 slow 切换时这些请求早就完成了 —— 这就是它"只有快速切才崩、且一直无法复现"的原因。
 *
 * ## 判据 = 同一个 clip + 连续次数 + 时间窗
 *
 * - **瞬时 burst**（切换期几十~几百毫秒内连续 miss）→ 不报：画不出来只是卡一下；
 * - **持续跨过时间窗**仍失败 → 报：宠物永远画不出来，不如明确告诉用户；
 * - 任意一帧解码成功 ⇒ 清零（切过去了，就不该再拿旧账算）。
 *
 * 两条时间窗故意不同：
 * - **损坏**（文件在、解码反复失败）→ [corruptWindowMs] 短（1.5s），没必要等；
 * - **缺失**（`open` 返回 null，可能只是竞态）→ [staleWindowMs] 长（10s），
 *   给切换/合并/删除留足缓冲；真永久的缺失十几秒后照样会报。
 *
 * 线程：只在 `FrameLoader` 的解码线程里调用（单线程），不需要加锁。
 *
 * @param threshold 同一 clip 连续失败几次才开始看时间窗。
 */
class FrameFailurePolicy(
    private val threshold: Int = 3,
    private val corruptWindowMs: Long = 1_500L,
    private val staleWindowMs: Long = 10_000L,
) {

    private var key: String? = null
    private var count = 0
    private var firstAtMs = 0L

    /** 解出一帧（任何 clip）就把失败账清零。 */
    fun onDecoded() {
        key = null
        count = 0
        firstAtMs = 0L
    }

    /**
     * 记一次失败。
     *
     * @param clipKey 同一个 clip 的身份（用 `clip.id`，不要用帧序号 —— 引擎拿不到帧就不会往前走，
     *   序号本身是稳定的；但用 clip id 能容忍"这一帧读不到、下一帧读到了"）。
     * @param stale `true` = 来源打不开（可能只是竞态）；`false` = 文件在但解码失败/抛异常。
     * @param nowMs 调用方给的时间（`SystemClock.elapsedRealtime()`），便于 JVM 单测注入。
     * @return `true` = 认定真坏，调用方去 `failed(...)`。
     */
    fun onFailure(clipKey: String, stale: Boolean, nowMs: Long): Boolean {
        if (clipKey != key) {
            key = clipKey
            count = 1
            firstAtMs = nowMs
        } else {
            count++
        }
        if (count < threshold) return false
        val window = if (stale) staleWindowMs else corruptWindowMs
        return nowMs - firstAtMs >= window
    }
}
