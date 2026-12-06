package com.bigfish.dshpet.pool

import java.util.UUID

/**
 * 互动池的一条台词（P4.5 第 6 条，`Phase4` 后的互动池补丁）。
 *
 * ## 为什么不再是 `String`
 * 旧模型 `List<String>` 有三个致命缺口：
 * ①**没有 id** —— 用户改了错别字，配套录音就再也对不上了（早期甚至靠"第 N 句配 loreN"猜，
 *   被用户当场质问过「你是怎么知道这个音频里说的是这句话的？」）；
 * ②**没有 audioUri** —— 自定义语音无处挂载；
 * ③**没有 enabled** —— 想临时关掉一条只能删。
 *
 * @param id UUID。**永不变**：`audioUri` 的文件名也用它，改了 id 就等于丢录音。
 *   迁移旧数据时用**确定性 UUID**（见 [PoolMigration.deterministicId]），同一份旧数据
 *   迁两次得到同样的 id —— 这样"迁了但没写盘"重跑也不会产生重复条目。
 * @param audioUri **私有目录相对路径**（如 `audio/3f2a….wav`），**绝不允许存 SAF URI**。
 *   SAF 授权随时可能失效（换机/清理/撤销），存 `content://` 等于给未来的自己埋雷。
 * @param category 分类，默认为 `"default"`。用户 2026-10-31 定案：**现在加**，
 *   「长痛不如短痛……总比以后用户存了 500 条台词，你再逼着他们做数据迁移要好」。UI 下阶段再补。
 * @param createdAt 创建时刻（迁移来的旧数据为 0，表示"未知"）。
 */
data class PhraseItem(
    val id: String,
    val text: String,
    val audioUri: String? = null,
    val enabled: Boolean = true,
    val category: String = DEFAULT_CATEGORY,
    val createdAt: Long = 0L,
    /**
     * TTS 生成状态（dsh125，四期 §5.4）：0 无语音 / 1 生成中 / 2 已生成 / 3 失败。
     *
     * 只用于**展示与断点续跑**：真正的"有没有语音"仍以 [audioUri] 为准
     * （用户手动导入的录音 ttsStatus 恒为 0，不该显示成"失败"）。
     */
    val ttsStatus: Int = TTS_NONE,
    /**
     * dsh175 / UB-30 **事后事实**层：上次生成时这句是否被打满了 `MAX_STEPS`（120 语义码）。
     *
     * 为什么存这个而不是靠字数阈值：`codes == MAX_STEPS` 是「确实被截断」的**零误报**证据，
     * 与字数、音素数、参考音频、模型版本全都无关；换个语速正常的包就不会再置位。
     * 字数阈值只能"猜可能"，而这个是"确实发生了"。
     *
     * **清除时机**：下次重新生成成功（且没打满）时必须置回 false，否则用户改短了句子
     * 还一直看到"被截断"。`ttsTruncated` 只对 `ttsStatus == TTS_DONE` 有意义。
     */
    val ttsTruncated: Boolean = false,
) {
    /** 音频是否仍然存在（调用方负责查文件系统）。 */
    val hasAudio: Boolean get() = !audioUri.isNullOrBlank()

    fun toJson(): JsonValue.Obj = JsonValue.Obj(
        linkedMapOf(
            "id" to JsonValue.Str(id),
            "text" to JsonValue.Str(text),
            "audioUri" to (audioUri?.let { JsonValue.Str(it) } ?: JsonValue.Null),
            "enabled" to JsonValue.Bool(enabled),
            "category" to JsonValue.Str(category),
            "createdAt" to JsonValue.Num(createdAt.toDouble()),
            "ttsStatus" to JsonValue.Num(ttsStatus.toDouble()),
            "ttsTruncated" to JsonValue.Bool(ttsTruncated),
        ),
    )

    companion object {
        const val DEFAULT_CATEGORY = "default"

        /** TTS 生成状态（dsh125，四期 §5.4）。0 无语音 / 1 生成中 / 2 已生成 / 3 失败。 */
        const val TTS_NONE = 0
        const val TTS_RUNNING = 1
        const val TTS_DONE = 2
        const val TTS_FAILED = 3

        /** 解析一条；缺 id/text 视为坏条目返回 null（迁移时丢弃并记 warning）。 */
        fun fromJson(node: JsonValue): PhraseItem? {
            val obj = node as? JsonValue.Obj ?: return null
            val text = obj.fields.str("text") ?: return null
            val id = obj.fields.str("id")
                ?: return null            // 没 id 的交给迁移层补，这里不猜
            return PhraseItem(
                id = id,
                text = text,
                audioUri = obj.fields.str("audioUri")?.takeIf { it.isNotBlank() },
                enabled = obj.fields.bool("enabled") ?: true,
                category = obj.fields.str("category") ?: DEFAULT_CATEGORY,
                createdAt = obj.fields.num("createdAt")?.toLong() ?: 0L,
                ttsStatus = obj.fields.num("ttsStatus")?.toInt()?.coerceIn(0, 3) ?: TTS_NONE,
                ttsTruncated = obj.fields.bool("ttsTruncated") ?: false,
            )
        }

        /**
         * 用一批新文本更新条目列表，**保证已有条目的 UUID 在任何增删改下都不变**。
         *
         * ## 为什么不能按位置匹配（用户 2026-10-31 点名必须现在改）
         * 按 index 配对的写法在"用户删掉中间一条"时会整体错位：旧 `[A,B,C]` 改后 `[A,C]`，
         * `C` 会拿到 `B` 的 id —— 于是 `C` 的文本配上 `B` 的录音，**音频映射全乱**。
         * 文档第 6 条迟早要做"单条删除/编辑"，留到 UI 阶段再改就是灾难。
         *
         * ## 算法：LCS 优先 + 同位置兜底
         * 1. 先对"旧文本序列 vs 新文本序列"求**最长公共子序列**，LCS 内的条目按顺序复用 id
         *    —— 这解决了"删掉中间几条，后面的 id 依然正确"。
         * 2. 没进 LCS 的新文本，再看**同 index 的旧条目是否还没被占用**，占用则复用
         *    —— 这解决了"改错别字（文本变了但位置没变）不该换 id"。
         * 3. 都不满足 → 全新 UUID。
         *
         * 台词池最多几百条，`O(n·m)` 的 LCS 表完全可接受。
         */
        fun mergeTexts(old: List<PhraseItem>, texts: List<String>): List<PhraseItem> {
            if (old.isEmpty()) return texts.map { create(it) }
            if (texts.isEmpty()) return emptyList()

            // ① LCS 表：dp[i][j] = old[i..] 与 texts[j..] 的最长公共长度
            val n = old.size
            val m = texts.size
            val dp = Array(n + 1) { IntArray(m + 1) }
            for (i in n - 1 downTo 0) {
                for (j in m - 1 downTo 0) {
                    dp[i][j] = if (old[i].text == texts[j]) {
                        dp[i + 1][j + 1] + 1
                    } else {
                        maxOf(dp[i + 1][j], dp[i][j + 1])
                    }
                }
            }

            // ② 回溯出配对：matched[j] = 与 texts[j] 文本相同的那条旧条目
            val matched = arrayOfNulls<PhraseItem>(m)
            var i = 0
            var j = 0
            while (i < n && j < m) {
                when {
                    old[i].text == texts[j] -> {
                        matched[j] = old[i]
                        i++
                        j++
                    }
                    dp[i + 1][j] >= dp[i][j + 1] -> i++
                    else -> j++
                }
            }

            // ③ 逐级兜底。LCS 只解决"有序删除"，还必须覆盖两种真实编辑方式：
            //    · 乱序/移动 —— LCS 对调换过的序列只能匹配到一条，得靠"文本全等"补
            //    · 改错别字 —— 文本变了，得靠"文本相似"认出是同一条
            val used = matched.filterNotNull().mapTo(mutableSetOf()) { it.id }
            val result = arrayOfNulls<PhraseItem>(m)
            matched.forEachIndexed { index, item -> result[index] = item }

            // ③-a 文本全等（未占用的旧条目里找同文本）—— 解决移动/乱序
            for (index in 0 until m) {
                if (result[index] != null) continue
                val cand = old.firstOrNull { it.id !in used && it.text == texts[index] }
                if (cand != null) {
                    result[index] = cand
                    used.add(cand.id)
                }
            }

            // ③-b 文本相似（一方是另一方的前缀/包含）—— 解决改错别字。
            //     要求较短一方至少 1 个字，避免空串匹配一切。
            for (index in 0 until m) {
                if (result[index] != null) continue
                val text = texts[index]
                if (text.isEmpty()) continue
                val cand = old.firstOrNull {
                    it.id !in used && similar(it.text, text)
                }
                if (cand != null) {
                    result[index] = cand
                    used.add(cand.id)
                }
            }

            // ③-c 同位置兜底（最后手段），已被占用的 id 绝不重复使用
            for (index in 0 until m) {
                if (result[index] != null) continue
                val sameIndex = old.getOrNull(index)
                if (sameIndex != null && sameIndex.id !in used) {
                    result[index] = sameIndex
                    used.add(sameIndex.id)
                }
            }

            return texts.mapIndexed { index, text ->
                val picked = result[index]
                if (picked != null) picked.copy(text = text) else create(text)
            }
        }

        /**
         * 两条文本是否"像是同一条被改了"。
         *
         * 只用前缀/包含这种保守判据，不做编辑距离 —— 台词很短（几个字到一句），
         * 编辑距离会把"你好"和"你好呀"判为相似（正确），也会把"一"和"二"判为相似（错误）。
         */
        private fun similar(a: String, b: String): Boolean {
            if (a.isEmpty() || b.isEmpty()) return false
            if (a == b) return true
            val shorter = if (a.length <= b.length) a else b
            val longer = if (a.length <= b.length) b else a
            return longer.startsWith(shorter) || longer.contains(shorter)
        }

        /** 新建一条（用户手动添加时用）。 */
        fun create(text: String, audioUri: String? = null, category: String = DEFAULT_CATEGORY): PhraseItem =
            PhraseItem(
                id = UUID.randomUUID().toString(),
                text = text,
                audioUri = audioUri,
                category = category,
                createdAt = System.currentTimeMillis(),
            )

        private fun Map<String, JsonValue>.str(key: String): String? =
            (this[key] as? JsonValue.Str)?.value

        private fun Map<String, JsonValue>.bool(key: String): Boolean? =
            (this[key] as? JsonValue.Bool)?.value

        private fun Map<String, JsonValue>.num(key: String): Double? =
            (this[key] as? JsonValue.Num)?.value
    }
}

/** 判定一个 `audioUri` 是否需要在迁移时**复制到私有目录**（纯逻辑，可单测）。 */
object AudioUriPolicy {

    /** 需要复制的方案前缀：SAF 与 file:// 都可能失效或不可读。 */
    private val FOREIGN_SCHEMES = listOf("content://", "file://", "http://", "https://")

    /** 已经是私有相对路径（不含 scheme，且以 audio/ 开头）。 */
    fun isLocalRelative(uri: String?): Boolean =
        uri != null && uri.isNotBlank() &&
            !uri.contains("://") && uri.startsWith("audio/")

    /** 需要复制：外部 scheme，或既不本地也不像路径的裸值。 */
    fun needsCopy(uri: String?): Boolean {
        if (uri.isNullOrBlank()) return false
        if (isLocalRelative(uri)) return false
        return FOREIGN_SCHEMES.any { uri.startsWith(it, ignoreCase = true) } || uri.contains("://")
    }

    /** 从 uri 里取文件名（复制时优先复用原扩展名）。 */
    fun extensionOf(uri: String): String {
        val name = uri.substringAfterLast('/').substringBefore('?')
        val ext = name.substringAfterLast('.', "")
        return if (ext.isNotEmpty() && ext.length <= 5) ".$ext" else ".wav"
    }
}