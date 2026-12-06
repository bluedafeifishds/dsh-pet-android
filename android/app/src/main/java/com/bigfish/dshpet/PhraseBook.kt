package com.bigfish.dshpet

import com.bigfish.dshpet.pool.PhraseState
import com.bigfish.dshpet.voice.VoiceLines
import kotlin.random.Random

/**
 * The user's self-talk lines, cleaned with the desktop's rules
 * (`pet/config.py::_clean_self_talk_texts`): strip, drop blanks, truncate to 120
 * characters, drop duplicates, keep order, and fall back to the built-in lines
 * when the user pool is empty.
 */
object PhraseBook {
    const val MAX_LENGTH = 120

    fun clean(lines: Iterable<String>): List<String> {
        val cleaned = ArrayList<String>()
        for (line in lines) {
            val text = line.trim().take(MAX_LENGTH)
            if (text.isNotEmpty() && text !in cleaned) cleaned += text
        }
        return cleaned
    }

    /**
     * Bug-03：输入法回给我们的换行有 `\n`、`\r\n`，个别机型是单个 `\r`。
     * 只按 `\n` 切会把 `\r` 留在行尾（看不见但存在），所以三种一起认。
     */
    private val lineBreak = Regex("\r\n|\r|\n")

    fun fromText(text: String): List<String> = clean(text.split(lineBreak))

    fun asText(pool: List<String>): String = pool.joinToString("\n")

    fun resolve(user: List<String>, builtin: List<String>): List<String> =
        if (user.isEmpty()) builtin else user

    fun pick(pool: List<String>, random: Random = Random.Default): String? =
        if (pool.isEmpty()) null else pool[random.nextInt(pool.size)]

    /**
     * 按状态的**内置台词**（P3.1）。
     *
     * 文本逐字取自上游 `lib/client.js` 的 `LINES`，分组取自 `GROUPS`——
     * **不是我们编的**。上一版我按"第 N 句配 loreN"猜配对，用户当场纠偏：
     * 「你是怎么知道这个音频里说的是这句话的？」。现在改为 key 绑定：
     * 每句文本都能反查出唯一 key，语音就播那个 key 的录音。
     *
     * 上游 `scheduleChatter()`（碎碎念）调的是 `sayFrom('idle')`，
     * 所以 [PhraseState.RAMBLE] 走 `idle` 组（idle1–10 + lore1–2，共 12 条）。
     */
    fun builtinFor(state: PhraseState): List<String> {
        val group = STATE_GROUP[state]
        if (group != null) {
            return VoiceLines.filesOf(group).mapNotNull { VoiceLines.textOf(it) }
        }
        val single = STATE_SINGLE[state] ?: return emptyList()
        return listOfNotNull(VoiceLines.textOf(single))
    }

    /** 状态 -> 上游分组。 */
    private val STATE_GROUP: Map<PhraseState, String> = mapOf(
        PhraseState.RAMBLE to "idle",
        PhraseState.IDLE to "idle",
        PhraseState.CLICK to "click",
        PhraseState.COMPANION to "family",
        // 拖动独立成池（用户 2026-11-21 推翻「拖动复用点击台词池」的旧需求）。
        // 上游 `drag` 组 = drag1 / drag2，两条的台词与 ogg 都在 `VoiceLines` 里。
        PhraseState.DRAG to "drag",
        // dsh240：天气池 = 14 条预录台词（9 天气 + 5 气温）。定向选 key，不走随机。
        PhraseState.WEATHER to "weather",
    )

    /** 状态 -> 单条录音 key（组里只有一条的）。 */
    private val STATE_SINGLE: Map<PhraseState, String> = mapOf(
        PhraseState.EAT to "eat1",
        PhraseState.ANGRY to "angry1",
    )
}
