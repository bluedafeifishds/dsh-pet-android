package com.bigfish.dshpet.pool

/**
 * 一个台词池：开关 + 条目。
 *
 * P4.5 第 6 条把 `texts: List<String>` 升级为 [items]：旧模型没有 id，
 * 用户一改错别字配套录音就对不上（早期甚至靠"第 N 句配 loreN"猜过）。
 *
 * 文本为空 = 回退内置默认（沿用 PhraseBook 的语义）。
 */
data class PhraseConfig(
    val enabled: Boolean = true,
    val items: List<PhraseItem> = emptyList(),
    /**
     * 用户在**内置台词**里屏蔽掉的句子（dsh248，原文逐条）。
     *
     * 为什么按"文本"而不是"内置 key"：内置台词的 key（`idle1`/`lore3`…）只在
     * `VoiceLines` 里，UI 拿到的是 `PhraseBook.builtinFor()` 给的**文本**；
     * 而文本与 key 是一一对应的（`VoiceLines.keyOfText` 同一套反查），
     * 存文本还能让"内置素材换了一版、某句没了"自然退化成一条空屏蔽，不会让状态卡死。
     *
     * 存在**每个状态自己的** [PhraseConfig] 里（不是池级一份）：`idle` 组同时是
     * 「闲置」和「碎碎念」的来源，用户在碎碎念里屏蔽一句，不该连带把闲置也屏蔽掉。
     */
    val hiddenBuiltin: List<String> = emptyList(),
) {
    /**
     * 可播报的文本（只取 `enabled`）。
     *
     * 保留这个派生属性是为了让既有调用点（`phrasesFor` / 模块 / UI 预览）
     * 一行都不用改——它们要的本来就是"能说的那几句"。
     */
    val texts: List<String> get() = items.filter { it.enabled }.map { it.text }
}

/** 图片播放顺序。 */
enum class ImageOrder { SEQUENCE, SHUFFLE }

/**
 * 移动 / 拖动的显示模式（需求：只有这两个事件有这个字段）。
 *
 * drag: AFTER_RELEASE（默认）/ DURING_DRAG / NONE
 * move: ONCE_ON_START（默认）/ WHOLE_MOVE / NONE
 */
enum class ImageMode {
    AFTER_RELEASE,
    DURING_DRAG,
    ONCE_ON_START,
    WHOLE_MOVE,
    NONE,
    ;

    companion object {
        /** 各事件的默认模式（需求点名的默认值）。 */
        fun defaultFor(event: ImageEvent): ImageMode = when (event) {
            ImageEvent.DRAG -> AFTER_RELEASE
            ImageEvent.MOVE -> ONCE_ON_START
            else -> NONE
        }

        fun fromKey(key: String?): ImageMode? = entries.firstOrNull { it.name.lowercase() == key }
    }
}

/** 一个图片事件的配置。批 2 起由 [com.bigfish.dshpet.ImageHost] 真正驱动显示。 */
data class ImageConfig(
    val enabled: Boolean = false,
    val folderUri: String? = null,
    val order: ImageOrder = ImageOrder.SEQUENCE,
    val displayMs: Int = DEFAULT_DISPLAY_MS,
    val mode: ImageMode = ImageMode.NONE,
    /** 文件夹里有效图片数（上限 200）。= [files].size，留字段是为了不改旧 JSON 也能读。 */
    val fileCount: Int = 0,
    /**
     * 可显示的图片 URI 列表（枚举时抓到的、已排序、已截断）。
     *
     * 为什么必须持久化而不是每次点击重扫：SAF 的 `resolver.query` 一次要几十到两百毫秒，
     * 放在点击/拖拽这种高频路径上就是肉眼可见的卡顿；而列表本身很小
     * （上限 200 条 × 约 80 字节 ≈ 16KB），存进 `InteractionImages.json` 完全划算。
     */
    val files: List<String> = emptyList(),
    /**
     * 已私有化的副本（P3 第 11 条，2026-10-31）。**播放时它优先于 [files]**。
     *
     * 用户 2026-10-31 定的迁移口径：「显示时优先私有副本 + 提示重新导入，绝对不要强制重选」。
     * 所以老存档里只有 [files]（SAF URI）时照旧能播，只是 UI 会标「需重新导入」；
     * 用户点一次导入，就多出这一份与授权无关的副本。
     */
    val local: List<LocalImage> = emptyList(),
    /** 「已忽略 N 个非图片文件」的清单。 */
    val ignored: List<String> = emptyList(),
    /** 播放游标；文件夹增删后归 0。 */
    val index: Int = 0,
) {
    companion object {
        const val DEFAULT_DISPLAY_MS = 3000
        const val MIN_DISPLAY_MS = 1000
        const val MAX_DISPLAY_MS = 10_000
        const val MAX_FILES = 200
    }
}

/**
 * 碎碎念三开关（需求 §162）：「三个开关独立持久化……互动池设置页新增"碎碎念"分组显示这三项，
 * 两处状态同步」——另一处是悬浮菜单的「碎碎念」子菜单。
 */
data class RambleConfig(
    /**
     * 自动碎碎念总开关。**默认关**（v9.0 铁律：主动发声必须用户明确打开）。
     * 历史：dsh62 之前这里是 `true`，P3.1 按用户批准的方案改为默认关。
     */
    val auto: Boolean = false,
    /** 是否弹气泡（字幕）。与 [voice] 至少开一个，否则是空转。 */
    val bubble: Boolean = true,
    /** 是否播语音。P3.1 起真正可用（内置 lore1–lore9）。 */
    val voice: Boolean = true,
    /** 两次自动碎碎念的间隔下限（秒），用户口径 3–10 分钟。 */
    val minSeconds: Float = 180f,
    /** 间隔上限（秒）。 */
    val maxSeconds: Float = 600f,
) {
    /**
     * 归一化：坏值自愈，且**不允许存成"开着但什么都不做"的空转状态**。
     *
     * 用户 2026-10-25 拍板的三开关联动里，最后一行就是「自动开、气泡关、语音关」
     * 必须拒绝——那种组合等于假开关，用户会以为坏了。
     */
    fun normalized(): RambleConfig {
        var lo = minSeconds.takeIf { it.isFinite() } ?: 180f
        var hi = maxSeconds.takeIf { it.isFinite() } ?: 600f
        lo = lo.coerceIn(MIN_INTERVAL, MAX_INTERVAL)
        hi = hi.coerceIn(MIN_INTERVAL, MAX_INTERVAL)
        if (hi < lo) {
            val t = lo
            lo = hi
            hi = t
        }
        // 空转自愈：自动开启时至少要有一种输出。
        val fixedBubble = if (auto && !bubble && !voice) true else bubble
        return copy(minSeconds = lo, maxSeconds = hi, bubble = fixedBubble)
    }

    companion object {
        /** 间隔滑块下限：1 分钟。 */
        const val MIN_INTERVAL = 60f

        /** 间隔滑块上限：30 分钟。 */
        const val MAX_INTERVAL = 1800f
    }
}

/**
 * 互动池总模型 = 台词池 + 图片配置 + 碎碎念。
 *
 * 与 `PetOptions`（设置）分开存：台词文本可能很长、要能手改/导出，放 SharedPreferences 不合适。
 * 但**读取入口同样单一**：都经 `PoolRepository.pool` 这一个 `StateFlow`。
 */
data class InteractionPool(
    val version: Int = VERSION,
    val phrases: Map<PhraseState, PhraseConfig> = emptyPhrases(),
    val images: Map<ImageEvent, ImageConfig> = emptyImages(),
    val ramble: RambleConfig = RambleConfig(),
    /**
     * **全局图片库**（用户 2026-10-25 要求）：所有图片事件的兜底文件夹。
     *
     * 用户原话是「在 ImageConfig 中新增全局字段」，但实现放在**池级**：全局库只有一份真相，
     * 复制到 5 个 `ImageConfig` 里迟早会出现「A 事件指向新目录、B 事件还指向旧目录」的
     * 不一致（而且存 5 份等于 5 个可能写坏的副本）。读取优先级见 [PoolRules.folderFor]。
     *
     * 为空串/null 都算"没设"，不用调用方自己判空。
     */
    val globalFolderUri: String? = null,
    /**
     * 全局库扫出来的图片 URI 列表（P2.5 批 2 起必须有，否则兜底过来的事件永远无图可播）。
     *
     * 单独放池级而不是复制进 5 个 `ImageConfig`：一份真相，扫描一次全部事件受益。
     */
    val globalFiles: List<String> = emptyList(),
    /**
     * 全局库的私有副本（与 [InteractionPool.imagesOf] 的 `local` 同构，播放时优先）。
     *
     * 放池级而不是复制到 5 个 `ImageConfig`：一份真相，导入一次全部事件受益。
     */
    val globalLocal: List<LocalImage> = emptyList(),
    /** 全局库自己的播放游标（与各事件游标互不干扰）。 */
    val globalIndex: Int = 0,
) {
    fun phrasesOf(state: PhraseState): PhraseConfig = phrases[state] ?: PhraseConfig()

    /**
     * **内置台词**里这一状态还剩几句能说（dsh248）。
     *
     * ## 这不是"真源"
     * 内置台词的真源永远在 [com.bigfish.dshpet.PhraseBook.builtinFor]（文本来自
     * `VoiceLines`，脚本/录音绑定在那里）。本方法只做**一件纯事**：按用户屏蔽清单过滤，
     * 服务只是"取用方"——它调 `visibleBuiltin(state, PhraseBook.builtinFor(state))`。
     * 这样隐藏清单为空时输出与 `builtinFor` **逐条相同**（有单测钉住），
     * 而且过滤逻辑永远只有这一处。
     *
     * @param builtin `PhraseBook.builtinFor(state)` 的结果
     * @return `null` = 这个状态本来就没有内置台词（调用方继续走自己的兜底，例如
     *   manifest 的通用短语）；非 null = 过滤后的列表，**可能为空表**（用户把内置全屏蔽了
     *   ⇒ 这个状态就是不说话，这是用户自己选的，不是故障）。
     */
    fun visibleBuiltin(state: PhraseState, builtin: List<String>): List<String>? {
        if (builtin.isEmpty()) return null
        val hidden = phrasesOf(state).hiddenBuiltin
        if (hidden.isEmpty()) return builtin
        val drop = hidden.toHashSet()
        return builtin.filterNot { it in drop }
    }

    fun imagesOf(event: ImageEvent): ImageConfig = images[event] ?: ImageConfig()

    /** 该状态的台词开关是否真的生效（开关 + 池非空）。空池由调用方回退内置默认。 */
    fun speaksIn(state: PhraseState): Boolean = phrasesOf(state).enabled

    /**
     * 按文本反查这一句的**配套录音**（P4.5 第 6 条最后一半：让自定义台词真的出声）。
     *
     * ## 为什么是"按文本反查"而不是给 `showPhrase` 加 `PhraseItem` 参数
     * `showPhrase` 是模块接口（`PetModule`）上的方法，被 6 个模块共用。给它加一个
     * "条目"参数等于让**每个调用点都认识台词池**这个概念；而文本本来就是调用点唯一的
     * 输入，且 `VoiceLines.keyOfText(text)` 已经是同一套反查思路——两种降级共用一条通道，
     * 调用方一行不用改。
     *
     * @param state 优先在这个池里找。同一句话可能同时存在于点击池与碎碎念池，
     *   各自的录音可以不同，所以先按"这句是被谁触发的"取，再全局兜底。
     * @return 私有目录相对路径（如 `audio/3f2a….wav`）；没有配套录音返回 null。
     */
    fun audioUriOf(text: String, state: PhraseState? = null): String? {
        if (text.isBlank()) return null
        val preferred = state?.let { phrasesOf(it).items } ?: emptyList()
        preferred.firstAudioFor(text)?.let { return it }
        for (config in phrases.values) {
            config.items.firstAudioFor(text)?.let { return it }
        }
        return null
    }

    /** 只看 `enabled` 的条目：被关掉的台词本来就不会被念出来。 */
    private fun List<PhraseItem>.firstAudioFor(text: String): String? =
        firstOrNull { it.enabled && it.hasAudio && it.text == text }?.audioUri

    companion object {
        /** JSON 结构版本。加字段要 +1，并在 Store 里写迁移。 */
        /**
         * 存储格式版本。
         *
         * - `1`：P2.4 起。`ramble.voice` 是**假开关**（存了也没用，语音没接）。
         * - `2`：P3.1 起。语音真的接通了，所以 v1 存档里的 `voice` 值不可信——
         *   它是当年的占位默认（false），不代表用户的真实意愿。读到 v1 时一律按
         *   "愿意听"处理，否则老用户升级后永远听不到声音，还会以为功能坏了。
         * - `4`：P3 第 11 条起。`images.<事件>.local` / `globalLocal`（私有副本）。
         *   缺这个字段的老存档**不需要迁移动作**：读出来是空列表，播放自动退回
         *   `files`（SAF URI），UI 提示"需重新导入"，用户点一次就补上。
         */
        const val VERSION = 4

        fun emptyPhrases(): Map<PhraseState, PhraseConfig> =
            PhraseState.entries.associateWith { PhraseConfig() }

        fun emptyImages(): Map<ImageEvent, ImageConfig> =
            ImageEvent.entries.associateWith { ImageConfig(mode = ImageMode.defaultFor(it)) }

        fun defaults(): InteractionPool = InteractionPool()

        /**
         * 从两个 JSON 文件还原（`PhrasePool.json` + `InteractionImages.json`）。
         * **任何缺字段/坏值都回退默认**，绝不抛出——
         * 用户手改坏了文件应该退回默认池，而不是让 App 起不来。
         * 未知的 key 直接丢弃（前向兼容：新版本写的字段老版本读得动）。
         */
        /**
         * 读一个池的条目。
         *
         * 新格式直接读 `items`；旧格式（只有 `texts` 纯字符串）**现场迁移**并补
         * 确定性 UUID —— 这样"读盘"本身就是幂等迁移，不需要单独跑一次迁移脚本。
         */
        private fun readItems(node: JsonValue): List<PhraseItem> {
            val obj = node as? JsonValue.Obj ?: return emptyList()
            val itemsNode = obj.fields["items"] as? JsonValue.Arr
            if (itemsNode != null) {
                return itemsNode.items.mapNotNull { PhraseItem.fromJson(it) }
            }
            return node.stringListField("texts").mapIndexed { index, text ->
                PhraseItem(PoolMigration.deterministicId(text, index), text)
            }
        }

        fun fromJson(phrasesRoot: JsonValue?, imagesRoot: JsonValue?): InteractionPool {
            val phrasesJson = phrasesRoot.field("phrases")
            val imagesJson = imagesRoot.field("images")
            val phrases = PhraseState.entries.associateWith { state ->
                val node = phrasesJson?.field(state.key)
                if (node == null) {
                    PhraseConfig()
                } else {
                    PhraseConfig(
                        enabled = node.boolField("enabled", true),
                        items = readItems(node),
                        // dsh248（可选字段）：老存档没有就是空表，行为与改动前完全一致。
                        hiddenBuiltin = node.stringListField("hiddenBuiltin"),
                    )
                }
            }
            val images = ImageEvent.entries.associateWith { event ->
                val node = imagesJson?.field(event.key)
                if (node == null) {
                    ImageConfig(mode = ImageMode.defaultFor(event))
                } else {
                    ImageConfig(
                        enabled = node.boolField("enabled", false),
                        folderUri = node.stringField("folderUri"),
                        order = ImageOrder.entries
                            .firstOrNull { it.name.lowercase() == node.stringField("order") }
                            ?: ImageOrder.SEQUENCE,
                        displayMs = node.intField("displayMs", ImageConfig.DEFAULT_DISPLAY_MS)
                            .coerceIn(ImageConfig.MIN_DISPLAY_MS, ImageConfig.MAX_DISPLAY_MS),
                        mode = ImageMode.fromKey(node.stringField("mode"))
                            ?: ImageMode.defaultFor(event),
                        fileCount = node.intField("fileCount", 0).coerceAtLeast(0),
                        files = node.stringListField("files"),
                        local = LocalImage.list(node.arrayField("local")),
                        ignored = node.stringListField("ignored"),
                        index = node.intField("index", 0).coerceAtLeast(0),
                    )
                }
            }
            val rambleNode = phrasesRoot.field("ramble")
            // v1 的 voice 是假开关（存了也没用），它的 false 不代表用户不想听 ->
            // 按"愿意听"迁移一次，不然老用户升级后一句话都不会响。
            val storedVersion = phrasesRoot.intField("version", 1)
            val legacyVoice = storedVersion < 2
            return InteractionPool(
                version = VERSION,
                phrases = phrases,
                images = images,
                ramble = RambleConfig(
                    auto = rambleNode.boolField("auto", false),
                    bubble = rambleNode.boolField("bubble", true),
                    voice = if (legacyVoice) true else rambleNode.boolField("voice", true),
                    minSeconds = rambleNode.doubleField("minSeconds", 180.0).toFloat(),
                    maxSeconds = rambleNode.doubleField("maxSeconds", 600.0).toFloat(),
                ).normalized(),
                globalFolderUri = imagesRoot.stringField("globalFolderUri"),
                globalFiles = imagesRoot.stringListField("globalFiles"),
                globalLocal = LocalImage.list(imagesRoot.arrayField("globalLocal")),
                globalIndex = imagesRoot.intField("globalIndex", 0).coerceAtLeast(0),
            )
        }
    }

    /** `PhrasePool.json`：用户手写内容（台词 + 碎碎念三开关）。人类可读、可导出、可手改。 */
    fun toPhrasesJson(): String = Json.write(
        JsonValue.Obj(
            linkedMapOf(
                "version" to JsonValue.Num(version.toDouble()),
                "phrases" to JsonValue.Obj(
                    PhraseState.entries.associate { state ->
                        val config = phrasesOf(state)
                        state.key to JsonValue.Obj(
                            linkedMapOf(
                                "enabled" to JsonValue.Bool(config.enabled),
                                "items" to JsonValue.Arr(config.items.map { it.toJson() }),
                                // dsh248：被屏蔽的内置台词。写空表也无害（老版本读到空表 = 不屏蔽）。
                                "hiddenBuiltin" to JsonValue.Arr(
                                    config.hiddenBuiltin.map { JsonValue.Str(it) },
                                ),
                                // texts 继续写（含 disabled 的），让老版本还能读；
                                // 新版本只认 items，texts 是前向兼容的冗余字段。
                                "texts" to JsonValue.Arr(config.items.map { JsonValue.Str(it.text) }),
                            ),
                        )
                    },
                ),
                "ramble" to JsonValue.Obj(
                    linkedMapOf(
                        "auto" to JsonValue.Bool(ramble.auto),
                        "bubble" to JsonValue.Bool(ramble.bubble),
                        "voice" to JsonValue.Bool(ramble.voice),
                        "minSeconds" to JsonValue.Num(ramble.minSeconds.toDouble()),
                        "maxSeconds" to JsonValue.Num(ramble.maxSeconds.toDouble()),
                    ),
                ),
            ),
        ),
    )

    /**
     * `InteractionImages.json`：机器状态（URI/顺序/时长/索引/忽略清单）。
     *
     * 和台词拆开是为了——图片索引每播放一张就变，不该连带重写用户手写的台词文件。
     */
    fun toImagesJson(): String = Json.write(
        JsonValue.Obj(
            linkedMapOf(
                "version" to JsonValue.Num(version.toDouble()),
                // 全局图片库与 images 同级：它不隶属任何单个事件，和 images 一样属于"机器状态"。
                "globalFolderUri" to (globalFolderUri?.let { JsonValue.Str(it) }
                    ?: JsonValue.Null),
                "globalFiles" to JsonValue.Arr(globalFiles.map { JsonValue.Str(it) }),
                "globalLocal" to LocalImage.array(globalLocal),
                "globalIndex" to JsonValue.Num(globalIndex.toDouble()),
                "images" to JsonValue.Obj(
                    ImageEvent.entries.associate { event ->
                        val config = imagesOf(event)
                        event.key to JsonValue.Obj(
                            linkedMapOf(
                                "enabled" to JsonValue.Bool(config.enabled),
                                "folderUri" to (config.folderUri?.let { JsonValue.Str(it) }
                                    ?: JsonValue.Null),
                                "order" to JsonValue.Str(config.order.name.lowercase()),
                                "displayMs" to JsonValue.Num(config.displayMs.toDouble()),
                                "mode" to JsonValue.Str(config.mode.name.lowercase()),
                                "fileCount" to JsonValue.Num(config.fileCount.toDouble()),
                                "files" to JsonValue.Arr(config.files.map { JsonValue.Str(it) }),
                                "local" to LocalImage.array(config.local),
                                "ignored" to JsonValue.Arr(config.ignored.map { JsonValue.Str(it) }),
                                "index" to JsonValue.Num(config.index.toDouble()),
                            ),
                        )
                    },
                ),
            ),
        ),
    )
}