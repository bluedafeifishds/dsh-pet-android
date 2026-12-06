package com.bigfish.dshpet.lifecycle

/**
 * 自愈策略（P4 阶段 4，§4.2/§4.6）。
 *
 * 把 [WindowHealth.Verdict] 翻译成**该做哪一档修复**，并负责"修不好就升级"的规则。
 *
 * ## 为什么要有升级链而不是一步到位
 * 幽灵化的根因常常是叠加的：Choreographer 链断了 → 画面冻结，同时因为没重绘，
 * insets 也没被重新计算。先 L1 修好链，再看 insets 是否恢复；一上来就 remount
 * 是最贵的操作（要拆窗建窗），而且会让用户看到闪一下。
 *
 * ## 失败升级的终点是"通知 + 放弃"，不是无限重试
 * §4.6 裁决 13：国产 ROM 会把"反复重建悬浮窗"判成恶意行为并强杀。
 *
 * 纯逻辑，零 Android 依赖。
 */
object SelfHealPolicy {

    /** 修复档位，数字越大越重。 */
    enum class Level(val code: Int) {
        NONE(0),
        /** L1：invalidate，救"画面冻结"。 */
        L1_INVALIDATE(1),
        /** L2：复位 alpha/visibility/NOT_TOUCHABLE，救"看不见/点不动"。 */
        L2_RESTORE(2),
        /** L3：重装 TouchInsets，救"点位错"。 */
        L3_INSETS(3),
        /** L4：removeView → addView，救"被系统拆窗/Surface 死"。 */
        L4_REMOUNT(4),
        /** 放弃：发通知，等用户手动点。 */
        GIVE_UP(5),
    }

    /** 一档修复最多连续尝试几次，超过就升级到下一档。 */
    const val MAX_ATTEMPTS_PER_LEVEL = 2

    /** 单次唤醒（USER_PRESENT）内最多重挂载几次。超过说明系统就是不让我们建窗。 */
    const val MAX_REMOUNT_PER_WAKE = 1

    /** 本次唤醒周期内的尝试记录。由调用方持有、在 USER_PRESENT 时清零。 */
    data class Attempts(
        val l1: Int = 0,
        val l2: Int = 0,
        val l3: Int = 0,
        val remounts: Int = 0,
    ) {
        fun bump(level: Level): Attempts = when (level) {
            Level.L1_INVALIDATE -> copy(l1 = l1 + 1)
            Level.L2_RESTORE -> copy(l2 = l2 + 1)
            Level.L3_INSETS -> copy(l3 = l3 + 1)
            Level.L4_REMOUNT -> copy(remounts = remounts + 1)
            else -> this
        }

        fun countOf(level: Level): Int = when (level) {
            Level.L1_INVALIDATE -> l1
            Level.L2_RESTORE -> l2
            Level.L3_INSETS -> l3
            Level.L4_REMOUNT -> remounts
            else -> 0
        }
    }

    data class Decision(
        val level: Level,
        /** 为什么要做这一档（写进 dump，便于真机对账）。 */
        val reason: String,
    ) {
        val actionable: Boolean get() = level != Level.NONE && level != Level.GIVE_UP
        val giveUp: Boolean get() = level == Level.GIVE_UP
    }

    /**
     * 决定本次该做什么。
     *
     * 规则：
     * - `OK` → NONE（什么都不做，这是绝大多数唤醒的结局）。
     * - `DETACHED` → 直接 L4（窗口都没了，L1/L2 一定无效）。
     * - 其余症状 → 对症的那一档；若该档已试满 [MAX_ATTEMPTS_PER_LEVEL] 次，
     *   **升级**到下一档；L4 也试满 → GIVE_UP。
     */
    fun decide(verdict: WindowHealth.Verdict, attempts: Attempts): Decision = when (verdict) {
        WindowHealth.Verdict.OK -> Decision(Level.NONE, "healthy")

        WindowHealth.Verdict.DETACHED -> {
            if (attempts.remounts >= MAX_REMOUNT_PER_WAKE) {
                Decision(Level.GIVE_UP, "remount-denied-${attempts.remounts}")
            } else {
                Decision(Level.L4_REMOUNT, "window-detached")
            }
        }

        WindowHealth.Verdict.FROZEN -> escalate(Level.L1_INVALIDATE, attempts, "frozen")

        WindowHealth.Verdict.INVISIBLE -> escalate(Level.L2_RESTORE, attempts, "invisible")

        WindowHealth.Verdict.UNTOUCHABLE -> escalate(Level.L2_RESTORE, attempts, "untouchable")

        WindowHealth.Verdict.INSETS_MISSING -> escalate(Level.L3_INSETS, attempts, "insets-missing")

        // SURFACE_DEAD 在本项目的普通 View 窗口里不会单独出现（SurfaceView 才有），
        // 出现就按"窗口不可用"处理，同等重挂载。
        WindowHealth.Verdict.SURFACE_DEAD -> {
            if (attempts.remounts >= MAX_REMOUNT_PER_WAKE) {
                Decision(Level.GIVE_UP, "surface-dead-no-remount-left")
            } else {
                Decision(Level.L4_REMOUNT, "surface-dead")
            }
        }
    }

    /** 该档试满了就升一档；L4 满了就放弃。 */
    private fun escalate(level: Level, attempts: Attempts, reason: String): Decision {
        var current = level
        while (true) {
            val used = attempts.countOf(current)
            if (used < MAX_ATTEMPTS_PER_LEVEL) {
                return Decision(current, "$reason@L${current.code}#${used + 1}")
            }
            current = next(current)
            if (current == Level.GIVE_UP) {
                return Decision(Level.GIVE_UP, "$reason-exhausted")
            }
            if (current == Level.L4_REMOUNT && attempts.remounts >= MAX_REMOUNT_PER_WAKE) {
                return Decision(Level.GIVE_UP, "$reason-remount-denied")
            }
        }
    }

    /** 升级链：L1 → L2 → L3 → L4 → GIVE_UP。 */
    fun next(level: Level): Level = when (level) {
        Level.NONE -> Level.NONE
        Level.L1_INVALIDATE -> Level.L2_RESTORE
        Level.L2_RESTORE -> Level.L3_INSETS
        Level.L3_INSETS -> Level.L4_REMOUNT
        Level.L4_REMOUNT -> Level.GIVE_UP
        Level.GIVE_UP -> Level.GIVE_UP
    }

    /** dump 用的档位名（`healL1=2` 这类）。 */
    fun dumpKey(level: Level): String = "healL${level.code}"
}