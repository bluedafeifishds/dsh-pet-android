package com.bigfish.dshpet.actions

/**
 * 动作菜单的**显式分组表**（FR-09 数据层，dsh188）。
 *
 * ## 为什么必须是一张数据表，而不是从素材里推断
 *
 * 素材 `part.json` 里只有 `category` 一个字段，取值 `random` 89 / `events` 6 / `click` 5 /
 * `move` 3 / `turn`·`drag`·`idle` 各 1 —— **`random` 占 84%，和用户定的 9 个分类完全对不上**。
 * 按名字猜更不行：`吃我一拳` 会被误判成喂食，而 `偷吃零食被抓住` 反而**必须**归喂食。
 *
 * ⇒ 分组只能来自用户 2026-11-19 定稿的 `D:\DSH-Test\动作菜单_最终结构.md`。
 * 本文件由脚本 `tmp\gen_menu.py` 从那份 md **逐条转录**（不是手抄），并用
 * `tmp\clips_index.txt`（106 条素材实测索引）逐字比对过：名字 106/106 命中、无重复、
 * 无遗漏，各子分类条数与 md 声明逐组相等。
 *
 * ## 这个对象只回答「归属」，不负责「怎么显示」
 *
 * 菜单怎么排、怎么折叠、怎么置灰是 UI 批次的事。这里只有两个问题：
 * ① 某个动作属于哪个顶层 / 哪个子分类；② 某个顶层包含哪些动作。
 *
 * ## ⚠️ 一个必须写明的假设：**这张表只描述内置素材包**
 *
 * 106 条名字逐字来自内置素材（`assets` 里那 6+1 卷 zip）。**用户导入的第三方形象包不在这张表里** ——
 * 它们自带的动作会**全部落到「未分类」**（见 [classify]），并触发
 * `publishActionClips()` 里的 `Log.w`。
 *
 * 现在没有"带自己的动作集"的第三方形象包，所以这个假设成立；
 * **但别把这里当成一张"通用动作分类表"**：一旦真出现第三方动作包，
 * 正确做法是让形象包在 manifest 里**自带分组字段**（`menu: "动作/才艺"` 之类），
 * 用包内声明去扩展/覆盖这张表 —— **依然不许按名字猜**（理由见上）。
 *
 * ## 判据优先级：**表永远赢**（`ActionCatalog.tagsOf`）
 *
 * ① 先查这张表；② **表里没有**才退回素材的 `group`（`eat`/`food`）兜底。
 * 表说动作、素材 group 说 `eat` ⇒ **按动作**。理由：素材的 `category` 只反映打包时的
 * 文件归类，而这张表反映的是用户定稿的菜单结构 —— 两者冲突时以用户定的为准。
 *
 * ⚠️ **纯 Kotlin，零 Android 依赖** —— 分组错了要在 JVM 单测里就红，
 * 而不是等真机上看到「下五子棋出现在喂食里」。
 */
enum class MenuTop {
    /** 喂食：给宠物吃的东西。**只在喂食入口出现**，永不进动作列表。 */
    FEED,

    /** 动作：才艺 / 日常 / 节日 / 特效等一切非喂食动作。 */
    ACTION,
}

/** 一个子分类：属于哪个顶层 + 名字 + 该分类下的动作名（顺序即菜单顺序）。 */
data class MenuGroup(
    val top: MenuTop,
    val name: String,
    val actions: List<String>,
)

object ActionMenu {

    /** 不在分组表里的动作落到这个名字下（**不丢弃**，见 [classify]）。 */
    const val UNCLASSIFIED = "未分类"

    /**
     * 全部 13 个子分类（喂食 4 + 动作 9），顺序与用户定稿的 md 一致。
     *
     * **不要重排**：这个顺序就是菜单里用户看到的顺序（主食排在节令食品之前是有意的）。
     */
    val groups: List<MenuGroup> = listOf(
        MenuGroup(
            top = MenuTop.FEED,
            name = "主食",
            actions = listOf(
                "吃早餐","吃午餐","吃晚餐","吃白饭",
            ),
        ),
        MenuGroup(
            top = MenuTop.FEED,
            name = "节日食品",
            actions = listOf(
                "吃年糕","吃汤圆","吃粽子","吃腊八粥","吃重阳糕","吃长寿面","吃青团","吃饺子","中秋赏月吃月饼",
            ),
        ),
        MenuGroup(
            top = MenuTop.FEED,
            name = "零食与甜品",
            actions = listOf(
                "吃冰淇淋融化","吃糖葫芦","吃西瓜","大口吃零食","偷吃零食被抓住",
            ),
        ),
        MenuGroup(
            top = MenuTop.FEED,
            name = "特殊食物",
            actions = listOf(
                "吃大闸蟹","涮火锅","吃Token",
            ),
        ),
        MenuGroup(
            top = MenuTop.ACTION,
            name = "基础活动",
            actions = listOf(
                "点击回应-傲娇生气","点击回应-元气挥手","点击回应-害羞惊讶","点击回应-开心跃动","点击回应-挠痒咯咯笑","被鼠标拖拽悬空反馈",
                "待机呼吸休闲","左转奔跑","漂浮踏步","螃蟹走路","东张西望",
            ),
        ),
        MenuGroup(
            top = MenuTop.ACTION,
            name = "节日与季节",
            actions = listOf(
                "写福字","堆雪人","拆礼物","插茱萸赏菊","收红包","放孔明灯","放河灯","放烟花","穿针乞巧","舞狮头","被落叶淹没","装点圣诞树",
                "讨糖南瓜灯",
            ),
        ),
        MenuGroup(
            top = MenuTop.ACTION,
            name = "才艺与表演",
            actions = listOf(
                "三球抛接","优雅女仆舞","女仆屈膝礼仪","小提琴演奏","扑克魔术","吹笛子","轻快摇摆舞","可爱宅舞","踢毽子","整体换装试色",
            ),
        ),
        MenuGroup(
            top = MenuTop.ACTION,
            name = "游戏与玩具",
            actions = listOf(
                "下五子棋","原地专心玩魔方","原地敲击桌面互动","原地跳跃抓碎头顶物品","原地蹲下玩玩具汽车","吹气球","抽陀螺","玩水枪","玩游戏气急败坏",
                "被吓一跳","骑木马",
            ),
        ),
        MenuGroup(
            top = MenuTop.ACTION,
            name = "工作与学习",
            actions = listOf(
                "写代码","工作状态-原地踱步张望","工作状态-垂头叹气冒汗","工作状态-忙碌点按","工作状态-思考冒泡","工作状态-清点归档","工作状态-雀跃庆祝",
                "轻快记录",
            ),
        ),
        MenuGroup(
            top = MenuTop.ACTION,
            name = "日常生活",
            actions = listOf(
                "原地小憩沉眠","哈欠连天","悠闲哼歌","打瞌睡被惊醒","摇扇纳凉","撸猫","放风筝","晨间刷牙","照镜子","荡秋千","超大伸懒腰",
                "是啊，吃什么",
            ),
        ),
        MenuGroup(
            top = MenuTop.ACTION,
            name = "奇幻特效",
            actions = listOf(
                "凭空生花","动物环绕","原地重力下蹲压缩","变鸽子","小幅度原地360度旋转展示","用鲸鱼尾巴拍打地面","萌化小幽灵","蓝鲸现世",
                "蝴蝶蜜蜂环绕头顶开花","鲸鱼吐泡泡特效",
            ),
        ),
        MenuGroup(
            top = MenuTop.ACTION,
            name = "角色表达",
            actions = listOf(
                "深度思考碎碎念","碎碎念-发呆碎碎念","碎碎念-对屏碎碎念","碎碎念-擦桌碎碎念",
            ),
        ),
        MenuGroup(
            top = MenuTop.ACTION,
            name = "余额相关",
            actions = listOf(
                "余额-分文不剩","余额-袋空如洗","余额-数金皱眉","余额-金袋叮当","余额-钱袋如常","余额-钱袋满溢",
            ),
        ),
    )

    /** 动作名 → 所属分组。**同名的后一条会覆盖前一条**，所以单测里钉了「不许重复」。 */
    private val byAction: Map<String, MenuGroup> =
        groups.flatMap { g -> g.actions.map { a -> a to g } }.toMap()

    /** 全部动作数（喂食 + 动作）。dump 与单测都用它，避免两处各算一遍。 */
    val totalActions: Int get() = groups.sumOf { it.actions.size }

    /** 某个动作属于哪个分组；`null` = 表里没有它（素材多出来的动作）。 */
    fun groupOf(action: String): MenuGroup? = byAction[action.trim()]

    fun topOf(action: String): MenuTop? = groupOf(action)?.top

    fun groupsFor(top: MenuTop): List<MenuGroup> = groups.filter { it.top == top }

    /** 某个顶层要显示的动作名，按分组顺序摊平。 */
    fun actionsFor(top: MenuTop): List<String> = groupsFor(top).flatMap { it.actions }

    /**
     * 动作菜单的数据源：**喂食已被排除**。
     *
     * 用户 2026-11-07 的死命令：喂食类要**在数据源过滤**，绝不能在 UI 层隐藏 ——
     * 所以菜单只许读这里，不许自己再筛一遍。
     */
    fun actionMenu(): List<MenuGroup> = groupsFor(MenuTop.ACTION)

    /** 喂食菜单的数据源（只含 [MenuTop.FEED]）。 */
    fun feedMenu(): List<MenuGroup> = groupsFor(MenuTop.FEED)

    /**
     * 把一批 clip **按子分类分组**（dsh190 动作选择器用），返回顺序 = [groups] 的顺序，
     * 表外的落到最后那一组 [UNCLASSIFIED]。
     *
     * 为什么抽成纯函数而不是写在 Composable 里：折叠面板的**分组与顺序**是能被写错的，
     * 而 Compose 里的东西 JVM 单测碰不到。这里返回 `(组名, 该组 clip)`，UI 只负责画和折。
     *
     * 保持输入顺序（组内不重排）：素材顺序就是"上架顺序"。
     */
    fun groupClips(clips: List<ActionClip>): List<Pair<String, List<ActionClip>>> {
        if (clips.isEmpty()) return emptyList()
        val order = groups.map { it.name }
        val byName = LinkedHashMap<String, MutableList<ActionClip>>()
        // 先按分组表的顺序建好空桶，保证"某个组一个候选都没有"时**不出现空标题**（后面会滤掉）。
        for (g in groups) byName[g.name] = mutableListOf()
        byName[UNCLASSIFIED] = mutableListOf()
        for (clip in clips) {
            val name = groupOf(clip.name)?.name ?: UNCLASSIFIED
            byName.getOrPut(name) { mutableListOf() }.add(clip)
        }
        val ordered = byName.entries
            .filter { it.value.isNotEmpty() }
            .sortedBy { e ->
                if (e.key == UNCLASSIFIED) order.size else order.indexOf(e.key).let { if (it < 0) order.size else it }
            }
        return ordered.map { it.key to it.value.toList() }
    }

    /**
     * 归类，**永远给得出一个分组**：
     * 表里没有的动作落到 [UNCLASSIFIED]（顶层按 [MenuTop.ACTION]，免得它从菜单里消失）。
     *
     * @param onUnknown 表里没有时回调，调用方负责 `Log.w` —— **不许静默丢弃**：
     *   用户看不到「少了一个动作」，那是最难查的一类缺陷。
     */
    fun classify(action: String, onUnknown: (String) -> Unit = {}): MenuGroup {
        val name = action.trim()
        byAction[name]?.let { return it }
        onUnknown(name)
        return MenuGroup(MenuTop.ACTION, UNCLASSIFIED, listOf(name))
    }
}
