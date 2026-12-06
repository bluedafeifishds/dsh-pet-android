package com.bigfish.dshpet.pool

/**
 * 互斥规则：图片事件与台词池的双向互斥（原需求 §207–213）。
 *
 * ## ⚠️ 当前互斥是**整体关闭**的（用户 2026-11-21 拍板「要的就是全放开」）
 *
 * 经过：
 * 1. 用户先说「开了拖动图片就必须关点击台词」**其实也可以按 dsh-pet 一样，文字、图片同时显示**；
 * 2. 我先做了「只放开拖动那一对」，他明确回答「**要的就是全放开**」。
 *
 * ⇒ [MUTEX_ENABLED] = `false`：**图片事件和台词池可以随便同时开，互不关闭。**
 * ⚠️ 这只放开**配置层**。显示层仍受宪法 ⑤「图片与气泡绝不共存」约束 ——
 *    两个都开时，**实际播放仍由最后触发者顶掉前一个**，这是取舍不是失灵。
 *
 * **要恢复互斥：把 [MUTEX_ENABLED] 改回 `true`（一行）**，
 * 并把 `PoolRulesTest` 里「互不影响」那几条改回「开 A 关 B」。
 *
 * 仍然成立的两条铁律（恢复互斥后才起作用）：
 * 1. **「两者可都关」**——互斥不等于「必有一个开」。关掉一项时**绝不**自动打开它的对手。
 * 2. 互斥是**多对一**的：一个台词池可能被多个图片事件占用，任一方向的动作都要作用于**整组**。
 *
 * 纯函数、零 Android 依赖，逐对单测钉死（`PoolRulesTest`）。
 */
object PoolRules {

    /**
     * 互斥总开关。**当前为 `false`**（用户 2026-11-21「要的就是全放开」）。
     *
     * `false` ⇒ [applyPhraseToggle] / [applyImageToggle] 只改自己那一个开关，不连带关对手；
     * [conflicts] 恒 `false`（没有互斥规则，就没有"冲突"可言）。
     */
    const val MUTEX_ENABLED: Boolean = false

    /** 开/关某个台词池。互斥开启时顺带关掉它名下所有图片事件；当前互斥关闭，只改自己。 */
    fun applyPhraseToggle(pool: InteractionPool, state: PhraseState, on: Boolean): InteractionPool {
        val next = pool.copy(
            phrases = pool.phrases + (state to pool.phrasesOf(state).copy(enabled = on)),
        )
        // 关闭方向：什么都不连带做。用户可能就是想「两个都关」（需求原话）。
        if (!on || !MUTEX_ENABLED) return next
        // 打开方向：抢同一台词池的图片事件全关。
        // 一个池可能被多个事件占用，所以这里必须用 of(state) 而不是单一映射。
        val rivals = ImageEvent.of(state)
        if (rivals.isEmpty()) return next
        return next.copy(
            images = next.images.mapValues { (event, config) ->
                if (event in rivals) config.copy(enabled = false) else config
            },
        )
    }

    /** 开/关某个图片事件。互斥开启时顺带把它占用的台词池关掉；当前互斥关闭，只改自己。 */
    fun applyImageToggle(pool: InteractionPool, event: ImageEvent, on: Boolean): InteractionPool {
        val next = pool.copy(
            images = pool.images + (event to pool.imagesOf(event).copy(enabled = on)),
        )
        if (!on || !MUTEX_ENABLED) return next
        // 打开方向：它占用的那个台词池关。
        val state = event.phraseState
        return next.copy(
            phrases = next.phrases + (state to next.phrasesOf(state).copy(enabled = false)),
        )
    }

    /** 两个配置能否同时成立。纯查询，不改状态。**互斥关闭时恒 `false`**（本来就可以并存）。 */
    fun conflicts(pool: InteractionPool, state: PhraseState, event: ImageEvent): Boolean =
        MUTEX_ENABLED &&
            event.phraseState == state &&
            pool.speaksIn(state) &&
            pool.imagesOf(event).enabled

    /** 当前池里所有互斥冲突（正常流程下应恒为空；用于诊断与单测不变量）。 */
    fun conflicts(pool: InteractionPool): List<Pair<PhraseState, ImageEvent>> =
        PhraseState.entries.flatMap { state ->
            ImageEvent.of(state)
                .filter { event -> conflicts(pool, state, event) }
                .map { event -> state to event }
        }

    // ---- 全局图片库兜底（用户 2026-10-25）---------------------------------

    /**
     * 某个图片事件**实际该读哪个文件夹**。
     *
     * 优先级（用户原话「先看该事件是否有独立文件夹。如果有，用独立的；如果没有（或为空），
     * 自动回退去读取【全局图片库】。如果全局也没有，则静默不显示。」）：
     * 1. 事件自己的 `folderUri`（非空）
     * 2. [InteractionPool.globalFolderUri]（非空）
     * 3. `null` —— 调用方静默，不显示任何图片
     *
     * 空串一律当"没设"：SAF 取消或老数据里可能留下 `""`，不能让它挡住兜底。
     */
    fun folderFor(pool: InteractionPool, event: ImageEvent): String? {
        val own = pool.imagesOf(event).folderUri?.takeIf { it.isNotBlank() }
        if (own != null) return own
        return pool.globalFolderUri?.takeIf { it.isNotBlank() }
    }

    /**
     * 这个事件的图片是**从全局库兜底**来的吗（自己没配、全局有）。
     *
     * 单纯给 UI 用：这种状态下要提示「未单独配置，将使用全局图片库」，
     * 否则用户会以为"我明明选了全局库、为什么这个卡片还写着没选"。
     *
     * ⚠️ 判据必须和 [playSource] 一致（`dsh278`）：**有 `local` 就不算"走全局"**，
     * 否则「一键沿用」来的私有副本明明会播、卡片却写"将使用全局图片库"。
     */
    fun usesGlobal(pool: InteractionPool, event: ImageEvent): Boolean {
        val own = pool.imagesOf(event).folderUri
        val hasOwn = own != null && own.isNotBlank()
        if (hasOwn) return false
        if (pool.imagesOf(event).local.isNotEmpty()) return false
        return pool.globalFolderUri?.isNotBlank() == true
    }

    /** 设/清全局图片库。空串归一成 null，避免"看起来设了其实没设"。 */
    fun applyGlobalFolder(pool: InteractionPool, uri: String?): InteractionPool =
        pool.copy(globalFolderUri = uri?.takeIf { it.isNotBlank() })

    // ---- 播放源（P2.5 批 2）----------------------------------------------

    /** 一次播放实际用的列表 + 游标 + 顺序 + 它是不是全局库来的。 */
    data class PlaySource(
        val files: List<String>,
        val index: Int,
        val order: ImageOrder,
        /** true = 走全局库（游标要写 [InteractionPool.globalIndex]）。 */
        val global: Boolean,
        /**
         * true = [files] 里是**私有相对路径**（`images/<事件>/<uuid>.<ext>`），
         * false = 老存档里的 SAF `content://` URI。播放层据此决定要不要还原成 `File`。
         */
        val local: Boolean = false,
    )

    /**
     * 某个事件**实际要播的那一份列表**。
     *
     * 优先级（用户 2026-10-31 拍板「显示时优先私有副本」）：
     * 1. 自己的 **私有副本** `local`
     * 2. 自己还剩下的老 SAF 列表 `files`
     * 3. 全局库的私有副本 `globalLocal`
     * 4. 全局库的老 SAF 列表 `globalFiles`
     *
     * 注意比 [folderFor] 多一个条件：自己的文件夹存在但两列都空（选完没扫成、
     * 目录被删、权限失效）时，**仍然回退全局库**——只按 uri 判会出现
     * 「用户明明配了全局库、这张卡片却永远不出图」。
     *
     * 全局库固定用 SEQUENCE：它没有自己的顺序 UI，随机播放会让用户更难预期。
     */
    fun playSource(pool: InteractionPool, event: ImageEvent): PlaySource {
        val config = pool.imagesOf(event)
        // 私有副本是**不依赖外部授权**的那一份（用户 2026-10-31「显示时优先私有副本」），
        // 所以判定条件只能是"local 非空"，不能是"先有 folderUri"。旧写法要求 folderUri 非空，
        // 导致「一键沿用」复制进来的 local（`ImageCopy` 刻意不复制 folderUri）永不播放（dsh278）。
        //
        // 有意**不检查文件是否真实存在**：读取侧（`ImageHost`）对坏引用已有 skip 兜底，
        // 在这里 stat 一遍等于把 IO 塞回播放路径。别给它加 exists()。
        if (config.local.isNotEmpty()) {
            return PlaySource(
                files = config.local.map { it.rel },
                index = config.index,
                order = config.order,
                global = false,
                local = true,
            )
        }
        val own = config.folderUri?.takeIf { it.isNotBlank() }
        if (own != null) {
            if (config.files.isNotEmpty()) {
                return PlaySource(config.files, config.index, config.order, global = false)
            }
        }
        if (pool.globalLocal.isNotEmpty()) {
            return PlaySource(
                files = pool.globalLocal.map { it.rel },
                index = pool.globalIndex,
                order = ImageOrder.SEQUENCE,
                global = true,
                local = true,
            )
        }
        return PlaySource(pool.globalFiles, pool.globalIndex, ImageOrder.SEQUENCE, global = true)
    }

    /** 按相对路径找回这张私有副本的元信息（播放期要用它的 [LocalImage.playMs]）。 */
    fun localImageOf(pool: InteractionPool, event: ImageEvent, rel: String): LocalImage? {
        pool.imagesOf(event).local.firstOrNull { it.rel == rel }?.let { return it }
        return pool.globalLocal.firstOrNull { it.rel == rel }
    }

    /** 把推进后的游标写回**它该去的那个位置**（独立配置 or 全局库）。 */
    fun withCursor(pool: InteractionPool, event: ImageEvent, source: PlaySource, next: Int): InteractionPool =
        if (source.global) {
            pool.copy(globalIndex = next)
        } else {
            pool.copy(
                images = pool.images + (event to pool.imagesOf(event).copy(index = next)),
            )
        }
}