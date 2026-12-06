package com.bigfish.dshpet.pool

import com.bigfish.dshpet.PhraseBook
import com.bigfish.dshpet.config.ConfigPaths
import java.io.File

/**
 * 一键沿用另一个形象的**台词**（dsh257 / 155）。
 *
 * 用户原话（2026-11-28）：
 * > 「建议可以一键沿用另一个形象的台词，图片（省的用户配置）」
 * > 「动作这玩意儿就不能一键沿用，会出现以下问题。1，动作的形象和当前形象不符。
 * > 2，用户自己导入的形象与他自己导入的动作。」
 *
 * ⇒ **本类只处理台词**：图片另开（先查清图片是引用路径还是实体文件）、动作一行不碰。
 *
 * ## 复制什么、不复制什么
 * - ✅ 每个状态的 `texts`（即 `enabled == true` 的条目文本）；
 * - ❌ `hiddenBuiltin`（它只对**内置形象**有意义：屏蔽的是内置语料那 12 条。
 *   搬到第三方形象里没有任何消费方会读，纯垃圾数据，还会让"复制完发现有个看不见的屏蔽"）；
 * - ❌ 语音（`audioUri` 是**该形象私有目录**的相对路径，跨形象复制会指向不存在的文件）；
 * - ❌ `enabled`（每个状态的开关是"我要不要说这类话"，属于当前形象自己的决定）；
 * - ❌ 图片、碎碎念节奏等一切其它字段。
 *
 * ## 一次性
 * 复制是**单向读**：复制完两边各管各的，**不做联动继承**（用户要的是"省事"，不是"联动"）。
 */
object PhraseCopy {

    /**
     * 一个可复制的来源（另一个形象）。
     *
     * @param skinId `null` = 内置形象
     * @param texts 每个状态要复制的文本（已按该形象自己的设置算好：内置 = 自定义优先，
     *   没有自定义才回退 `PhraseBook` 语料；第三方 = 该形象池里的 `texts`）
     */
    data class Source(
        val skinId: String?,
        val name: String,
        val texts: Map<PhraseState, List<String>>,
    ) {
        /** 显示用的总条数。 */
        val lineCount: Int get() = texts.values.sumOf { it.size }
    }

    /** 某个池子"能说的台词"（按状态；空状态不列）。 */
    fun textsOf(pool: InteractionPool): Map<PhraseState, List<String>> =
        PhraseState.entries
            .associateWith { pool.phrasesOf(it).texts }
            .filterValues { it.isNotEmpty() }

    /** 某个状态现有的台词条数。 */
    fun countTexts(pool: InteractionPool, state: PhraseState): Int = pool.phrasesOf(state).texts.size

    /** 这个状态**已经有台词** ⇒ 覆盖前必须确认（不许静默冲掉用户手写的东西）。 */
    fun needsConfirm(target: InteractionPool, state: PhraseState): Boolean =
        countTexts(target, state) > 0

    /**
     * 把 [from] 在 **[state] 这一个状态**的文本写进 [to]。
     *
     * ## 为什么是单状态（155 收窄，2026-11-28）
     * 入口在**单状态编辑页**（用户正在编辑"待机"），他会理解成"把待机这套抄过来"。
     * 早先的整池覆盖版本会**清空来源里没有的状态**（那是删除，不是复制），还会关掉编辑页
     * —— 一个在"编辑某个状态"的页面里会清空其它状态的按钮，是最坏的那类破坏性操作。
     *
     * 写入的是 `PhraseConfig.items`（不是 `texts` 字段）：`texts` 只是序列化时的
     * 前向兼容冗余（`toPhrasesJson` 由 items 派生），读路径认 `items`；
     * 只写 `texts` 会出现"复制成功但页面什么都看不到"。
     *
     * @param confirmed 该状态已经有台词时必须为 true；否则返回 `null`（**什么都不写**）。
     * @return 新的池；`null` = 被确认门槛拦下。
     */
    fun applyForState(
        from: Source,
        state: PhraseState,
        to: InteractionPool,
        confirmed: Boolean = false,
    ): InteractionPool? {
        if (needsConfirm(to, state) && !confirmed) return null
        val texts = from.texts[state].orEmpty()
        // 只搬文本：新 id 由文本+序号确定性生成，不带走任何语音/分类/时间戳。
        val items = texts.mapIndexed { index, text ->
            PhraseItem(PoolMigration.deterministicId(text, index), text)
        }
        return to.copy(phrases = to.phrases + (state to to.phrasesOf(state).copy(items = items)))
    }

    /**
     * 列出**其它**形象里"确实有台词"的那些（含内置）。
     *
     * 读法：每个形象的池子都在自己的配置目录（[ConfigPaths]）里；**只读**，不写、不建目录
     * （`InteractionPoolStore.read()` 对不存在的文件返回默认池）。
     *
     * @param activeSkinId 当前形象（复制给自己没有意义，跳过）
     * @param skins 已装第三方形象 `(id, 显示名)`
     * @param builtinName 内置形象的显示名（文案由 UI 传，数据层不依赖 R）
     */
    fun sources(
        filesDir: File,
        activeSkinId: String?,
        skins: List<Pair<String, String>>,
        builtinName: String,
    ): List<Source> {
        val result = ArrayList<Source>()

        // 内置形象：自定义台词优先；某个状态没写过才回退内置语料（与 phrasesFor 同口径）。
        if (activeSkinId != null) {
            val builtinPool = runCatching {
                InteractionPoolStore(ConfigPaths.builtinDir(filesDir)).read()
            }.getOrDefault(InteractionPool.defaults())
            val texts = PhraseState.entries.associateWith { state ->
                builtinPool.phrasesOf(state).texts.ifEmpty {
                    builtinPool.visibleBuiltin(state, PhraseBook.builtinFor(state)).orEmpty()
                }
            }.filterValues { it.isNotEmpty() }
            if (texts.isNotEmpty()) result += Source(null, builtinName, texts)
        }

        for ((id, name) in skins) {
            if (id == activeSkinId) continue
            val pool = runCatching {
                InteractionPoolStore(ConfigPaths.dirFor(filesDir, id)).read()
            }.getOrNull() ?: continue
            val texts = textsOf(pool)
            if (texts.isNotEmpty()) result += Source(id, name, texts)
        }
        return result
    }
}
