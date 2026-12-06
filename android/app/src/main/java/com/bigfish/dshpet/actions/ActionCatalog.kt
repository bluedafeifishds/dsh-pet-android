package com.bigfish.dshpet.actions

/**
 * 动作词表与**数据层过滤**（dsh116）。
 *
 * 用户 2026-11-07 的死命令（原话）：
 * 「在读取素材库的 clips 时，请给动作打上标签（比如 tag: "food" 或 tag: "action"）。
 *   在渲染"动作选择器"的列表时，**直接在数据源过滤掉所有属于喂食的 clip，绝不能在 UI 层做隐藏**，
 *   防止以后出 Bug。」
 * 以及：「喂食的动作（动画）可以在动作列表中，但动作列表除去喂食类的动作**不可以**出现在喂食中，
 *   不然你在喂食中出现一个下五子棋的选项，可想而知用户会觉得有多别扭。」
 *
 * 两条口径冲突时以**后一条**（数据层过滤）为准：动作选择器里连喂食动画也不出现，
 * 喂食选择器里只出现喂食动画。这样两边永远不会串味。
 *
 * 这一层是纯函数，不碰 Android：UI 只负责把 [ActionCatalog.select] 的结果画出来。
 */
data class ActionClip(
    val id: String,
    val name: String,
    /** 素材包里的原始分组（eat / click / move / idle / random …）。 */
    val group: String,
    /**
     * **合成出来的占位动作**（dsh231）：`SkinCatalog` 对六个引擎必需组
     * （`idle/move/turn/click/drag/eat`）有兜底 —— 素材包缺某组时，它**复制一段真实动作、
     * 只改 `group`、`id` 不变**，保证 `PetEngine` 拿得到那个组。
     *
     * 这种副本是**引擎占位，不是用户可选的动作**：
     * - 它与被复制的那段**同名**，出现在列表里就是"同一动作两个条目"（真机实测：动作列表里出现两条同名）；
     * - 它不属于任何真实素材，用户选了它也没意义。
     *
     * ⇒ [ActionCatalog.select] 的 `ACTION` / `FEEDING` 两个用途都**排除**它；
     * 只有 `ALL`（dump / 单测）保留，方便排查"引擎组齐不齐"。
     * ⚠️ 排除发生在**数据层**，不是 UI 隐藏（用户 2026-11-07 死命令）。
     */
    val synthetic: Boolean = false,
)

enum class ActionTag { FOOD, ACTION }

enum class ActionPurpose {
    /** 动作配置（闲置/点击等"才艺"动作）：**排除** 喂食类。 */
    ACTION,

    /** 喂食配置：**只含** 喂食类。 */
    FEEDING,

    /** 预览/诊断：全都给（只在 dump 与测试里用，不给用户选）。 */
    ALL,
}

object ActionCatalog {

    /**
     * 喂食类的**旧**判据（只看素材 group）。
     *
     * ⚠️ 2026-11-20 dsh188 起，**首选判据是 [ActionMenu] 的显式分组表** ——
     * 素材只给 `category`（`random` 占 84%），根本分不出"吃年糕"是喂食、
     * "吃我一拳"不是。这两个 group 名只作为**表里没有时的兜底**保留：
     * 形象包可能带进素材之外的动作，那时至少还有旧的 group 线索可用。
     */
    val FOOD_GROUPS = setOf("eat", "food")

    /**
     * 219：自主“动作”类的排除组 = 引擎的六个状态组 + `anger`。
     *
     * 这些组是引擎状态，不属于“用户选一个才艺动作”的随机池；`select(ACTION)` 保留它们
     * 给「全部动作/状态自定义动作」，[selectActs] 才把它们排掉。
     */
    val CORE_GROUPS = setOf("idle", "move", "turn", "click", "drag", "eat", "anger")


    /**
     * 一个 clip 可能同时带多个标签；目前是互斥的，但保留 Set 便于将来加 `HIDDEN` 等。
     *
     * **判据顺序（dsh188 起）**：
     * ① 先查 [ActionMenu] 的显式分组表（用户定稿，106 条全覆盖）；
     * ② 表里没有（形象包自带的新动作）才退回素材 group 的旧判据。
     *
     * ⚠️ **永远不许改成"按中文名猜"**：`吃我一拳` 会被误判成喂食，
     * 而 `偷吃零食被抓住` 反而必须归喂食 —— 用户 2026-11-19 的原话就写了这一条。
     */
    fun tagsOf(clip: ActionClip): Set<ActionTag> = when (ActionMenu.topOf(clip.name)) {
        MenuTop.FEED -> setOf(ActionTag.FOOD)
        MenuTop.ACTION -> setOf(ActionTag.ACTION)
        null -> if (clip.group.lowercase() in FOOD_GROUPS) setOf(ActionTag.FOOD) else setOf(ActionTag.ACTION)
    }

    fun isFood(clip: ActionClip): Boolean = ActionTag.FOOD in tagsOf(clip)

    /**
     * 数据源过滤：UI **不许**自己再筛一遍。返回的顺序保持输入顺序（素材顺序即"上架顺序"）。
     *
     * dsh231：`ACTION` / `FEEDING` 额外排除 [ActionClip.synthetic]（必需组兜底副本）。
     * 理由见那个字段的注释 —— 它是引擎占位，与被复制的动作用同一个名字，
     * 放进列表就是"同名两条"（真机实测过）。`ALL` 保留它，dump 才能看出组齐不齐。
     */
    fun select(clips: List<ActionClip>, purpose: ActionPurpose): List<ActionClip> = when (purpose) {
        ActionPurpose.ACTION -> clips.filter { !it.synthetic && !isFood(it) }
        ActionPurpose.FEEDING -> clips.filter { !it.synthetic && isFood(it) }
        ActionPurpose.ALL -> clips
    }

    /**
     * 219：**只给“动作”权重用**的随机动作池。
     *
     * 与 [select] 的区别：额外排除 [CORE_GROUPS]（idle/move/turn/click/drag/eat/anger）。
     * `select(ACTION)` 仍然服务「全部动作」和状态自定义动作的候选，不能改它。
     *
     * 这样四类才互斥：待机权重为 0 时，不会从“动作”池里再抽到 `idle` 组动作。
     */
    fun selectActs(clips: List<ActionClip>): List<ActionClip> =
        clips.filter { !it.synthetic && !isFood(it) && it.group.lowercase() !in CORE_GROUPS }

    /**
     * 校验一次保存：把不属于该用途的 clip 剔除，并保留原顺序、去重。
     *
     * 为什么要在这里做而不是信任 UI：配置是**持久化数据**，换形象、旧配置文件、
     * 手改 JSON 都可能带进"下五子棋出现在喂食里"这种脏数据。保存入口必须自己把关。
     */
    fun sanitize(clips: List<ActionClip>, purpose: ActionPurpose, ids: List<String>): List<String> {
        val allowed = select(clips, purpose).map { it.id }.toSet()
        return ids.map { it.trim() }.filter { it.isNotEmpty() && it in allowed }.distinct()
    }
}