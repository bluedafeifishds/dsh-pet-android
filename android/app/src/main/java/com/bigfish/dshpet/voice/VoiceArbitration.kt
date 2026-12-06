package com.bigfish.dshpet.voice

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * 音频抢占仲裁（P3.1 起，P4.5 第 9 条补跟唱例外）。
 *
 * 用户原话（2026-10-25）：「高优先级音频（点击/菜单/互动）打断低优先级音频（碎碎念）时，
 * 低优先级必须**立刻彻底销毁（销毁队列、释放资源），绝对不允许断点续传或结束后恢复！**」
 * 「同级别自动触发，直接丢弃新的……防止语音重叠炸麦或轮番轰炸用户。」
 *
 * ## 三种裁决，没有第四种
 * [Verdict.PLAY] / [Verdict.STOP_THEN_PLAY] / [Verdict.DISCARD]。
 * 刻意没有 PAUSE / RESUME / QUEUE —— SoundPool 不提供暂停，而"暂停再恢复"正是
 * 真机上「互动说完，碎碎念又续上了」的观感来源。
 *
 * ## 跟唱例外（P4.5，审查文档 §3.1 裁决）
 * 第 9 条的"绝对销毁"与 P2 附录 C 的"跟唱断点恢复"正面冲突，裁决是：
 * **第 9 条作用域限定为 TTS / 碎碎念 / 互动台词 / 气泡；跟唱会话是唯一例外。**
 *
 * 用户 2026-10-31 定案实现方式：「选 **B**（`decide()` 加 `inKaraoke: Boolean` 参数，短路）。
 * 不要用方案 A（优先级队列）。跟唱是……唯一绝对例外，如果把它放进普通的优先级排序里，
 * 遇到极端并发（比如系统警报音+TTS+跟唱），很容易写出判断错误。用 `inKaraoke` 在最外层做短路，
 * **只要在跟唱，除了用户手动点击，任何音频都不准插嘴**，这是最稳妥的防守策略。」
 */
object VoiceArbitration {

    /** 谁在说。数值越大越重要。 */
    enum class Priority {
        /** 自动碎碎念、待机自言自语。可以被任何东西顶掉。 */
        LOW,

        /** 用户主动触发的互动：点击、菜单、进食、生气、天气播报。 */
        HIGH,

        /**
         * 用户**手动点击**造成的播报。跟唱期间唯一允许插嘴的来源（见 [decide]）。
         * 比 HIGH 更高：用户亲手点的东西永远最优先。
         */
        MANUAL,
    }

    enum class Verdict {
        /** 空闲，直接播。 */
        PLAY,

        /** 先彻底 stop 旧音频，再播新的。 */
        STOP_THEN_PLAY,

        /** 同级别或更低，丢弃新的。 */
        DISCARD,
    }

    /**
     * @param playing 正在播的优先级；null 表示当前没有音频在播
     * @param busy 上一段是否还没播完
     * @param inKaraoke 是否处于跟唱会话中（**最外层短路，优先于一切优先级比较**）
     */
    fun decide(
        incoming: Priority,
        playing: Priority?,
        busy: Boolean,
        inKaraoke: Boolean = false,
    ): Verdict = when {
        // ① 跟唱短路：只要在跟唱，除用户手动点击外一律 discard。
        //    这一条**必须排在最前面**——放进优先级比较里就会在并发下算错（用户原话）。
        inKaraoke && incoming != Priority.MANUAL -> Verdict.DISCARD

        // ② 空闲直接播
        !busy || playing == null -> Verdict.PLAY

        // ③ 更高优先级 → 先彻底销毁再播
        incoming.ordinal > playing.ordinal -> Verdict.STOP_THEN_PLAY

        // ④ 同级或更低 → 丢弃新的，不打断、不排队、不延迟补播
        else -> Verdict.DISCARD
    }

    /** 裁决结果的人类可读名（dump 用）。 */
    fun label(verdict: Verdict): String = when (verdict) {
        Verdict.PLAY -> "play"
        Verdict.STOP_THEN_PLAY -> "preempt"
        Verdict.DISCARD -> "discard"
    }
}

/**
 * 仲裁计数（P4.5 第 9 条验收要求：「丢弃加日志与计数，便于验收」）。
 *
 * 之前的痛点是"音频没响"无法分辨是没触发、被丢弃、还是真失败，
 * 只能靠 `lastPath` 一个字段猜。这里把三种结局各自计数。
 */
object VoiceStats {

    private val play = AtomicInteger()
    private val preempt = AtomicInteger()
    private val discard = AtomicInteger()
    private val last = AtomicReference("none")

    fun record(verdict: VoiceArbitration.Verdict) {
        when (verdict) {
            VoiceArbitration.Verdict.PLAY -> play.incrementAndGet()
            VoiceArbitration.Verdict.STOP_THEN_PLAY -> preempt.incrementAndGet()
            VoiceArbitration.Verdict.DISCARD -> discard.incrementAndGet()
        }
        last.set(VoiceArbitration.label(verdict))
    }

    /** 记一次"因跟唱而被拒绝"（单独计数，便于验证例外规则生效）。 */
    private val karaokeBlocked = AtomicInteger()

    fun recordKaraokeBlocked() {
        karaokeBlocked.incrementAndGet()
        last.set("karaoke-block")
    }

    val lastVerdict: String get() = last.get()

    fun dump(): String =
        "play=${play.get()} preempt=${preempt.get()} discard=${discard.get()}" +
            " karaokeBlocked=${karaokeBlocked.get()} last=${last.get()}"

    /** 测试用。 */
    fun reset() {
        play.set(0)
        preempt.set(0)
        discard.set(0)
        karaokeBlocked.set(0)
        last.set("none")
    }
}