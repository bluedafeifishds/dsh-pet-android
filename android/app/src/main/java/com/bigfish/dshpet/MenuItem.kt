package com.bigfish.dshpet

import com.bigfish.dshpet.actions.ActionMenu
import com.bigfish.dshpet.actions.MenuTop

/**
 * 菜单层级（用户 2026-10-25 批准的阶段2 计划 §5.1）。
 *
 * 需求把菜单分三种「打开方式」：普通项点了就关、跟唱原地切文案、插件/天气压栈开子页。
 * 骨架阶段先只实现**一层子菜单**（MAIN ↔ 子级），压栈与「点了不关」留给 P2.1 业务。
 */
enum class MenuLevel {
    MAIN, FEED, FEED_CLIPS, ACTION, ACTION_CLIPS, EXPRESSION, RAMBLE,

    /**
     * 「生成子代理」的形象列表（`dsh271`）。
     *
     * ## 为什么是**菜单里的新层级**，而不是 Dialog / AlertDialog
     *
     * 1. 菜单本身就是**独立 overlay 窗口**（`MenuHost` 直接在 `WindowManager` 上加 View），
     *    触发它的路径在 **Service** 里，根本没有 Activity 上下文 —— `AlertDialog(this)` 造不出来。
     * 2. 「小窗口、不覆盖宠物」是「点 `outside` 关闭菜单」这条机制的**前提**：菜单是一块贴着宠物的
     *    小卡片，点卡片外任意位置就关；换成全屏/居中弹窗，那条路径立刻断（而且会挡住宠物本身，
     *    用户看不到自己在给哪只选形象）。
     * 3. 复用菜单层级 = 天然获得「返回上一级」、最小 3 行高度、滚动与限高这些已经调好的行为。
     *
     * ⚠️ 别再这里改成 Dialog：`MenuHost` 没有 Activity，改了要么崩、要么得先把菜单改成 Activity，
     * 那是架构级改动，不是"顺手优化"。
     */
    SKIN,

    PLUGIN, WEATHER, SETTINGS,
}

/** 菜单阶段：之所以要区分 ENTERING，是因为需求规定「入场动画期间点菜单项 = 打断并关闭」。 */
enum class MenuPhase { CLOSED, ENTERING, FROZEN }

/** 菜单项点下去到底干什么。 */
enum class MenuAction {
    /** 打开二级子菜单（喂食/动作/表情/碎碎念）。 */
    OPEN_SUBMENU,

    /** 真的打开设置页。 */
    OPEN_SETTINGS,

    /** 关闭菜单并进入全局隐藏。 */
    HIDE,

    /** 直接把命令交给服务执行（[MenuItem.command]），这是「已实现功能」的唯一实现方式。 */
    COMMAND,

    /** 业务未接入：正式态下会被数据源过滤掉，绝不渲染。 */
    PLACEHOLDER,
}

/**
 * 一个菜单项。
 *
 * [implemented] 是「未实现项隐藏策略」的执行点：需求要求阶段2–8 期间未实现的项
 * **不建 View、不占位、不置灰，直接从数据源过滤**。所以过滤发生在 [MenuCatalog] 出数据时，
 * 而不是渲染时判空——渲染层永远拿不到不该显示的项。
 */
data class MenuItem(
    val id: String,
    val label: String,
    val action: MenuAction,
    val submenu: MenuLevel? = null,
    /** 分身菜单只显示「碎碎念/设置/隐藏」三项。 */
    val companionVisible: Boolean = false,
    /** [MenuAction.COMMAND] 要执行什么（约定见 [MenuCommand]）。 */
    val command: String? = null,
    /**
     * 只在**场上已经有小鲸鱼**时才出现（用户 2026-10-25 方案 A：「退出小鲸鱼」单独一项）。
     *
     * 这是「未实现项隐藏」同一条红线的另一面：条件不成立时它连 View 都不建，
     * 而不是置灰让用户点着猜。
     */
    val needsCompanion: Boolean = false,
    /**
     * dsh247：只在**长按的那一只是分身**时出现（"退出当前子代理"）。
     *
     * 与 [needsCompanion] 的区别：后者是"场上有分身"；这个要求**锚点本身是分身** ——
     * 长按母宠时不出现，避免"退出子代理"和母宠错位（用户 2026-12-06 拍板）。
     */
    val anchorCompanionOnly: Boolean = false,
    /**
     * dsh241：只在天气功能开着、且用户允许菜单入口时出现。
     * 与 [needsCompanion] 同一条"未实现项隐藏"红线：条件不成立就连 View 都不建。
     */
    val needsWeather: Boolean = false,
    /**
     * 是否已实现。[MenuAction.PLACEHOLDER] 天然就是未实现，所以默认由 action 推导出来，
     * 不用在 20 多个菜单项上逐个手写——写漏一个就会漏出一个空壳。
     */
    val implemented: Boolean = action != MenuAction.PLACEHOLDER,
    /**
     * 二级分类项携带的**分类名**（dsh233，如「游戏与玩具」）。
     *
     * 三级列表（[MenuLevel.ACTION_CLIPS]）靠它知道该列哪一类动作。
     * 不用从 `id` 反解：动作名/分类名里都可能带 `#`、`/`、空格，
     * 项目里已经吃过一次"`split("#")` 反解 id"的亏（见 [MenuCommand.ACTION_PLAY_PREFIX]）。
     */
    val group: String? = null,
)

/**
 * 菜单命令字面量。
 *
 * 用字符串而不是再加一层 sealed class：命令最终由 `PetOverlayService` 执行，
 * 而菜单层（可单测、无 Android 依赖）不该认识服务的方法签名。
 */
object MenuCommand {
    /** dsh241：菜单「天气预报」——立即查询一次（主动路径，绕过 30min/2min，只留 5 秒防连点）。 */
    const val WEATHER_QUERY = "weather.query"
    /** 暂停/继续所有宠物（切换）。 */
    const val PAUSE = "pause"

    /**
     * 动作菜单（dsh123）。
     *
     * `ACTION_PLAY_PREFIX` 后面接 `ClipSpec.id`：菜单项与命令**都**用这个前缀，
     * 服务端只认"前缀 + id"这一种形状——id 里可能带 `#`（形象包是 `<skin>#<group>`），
     * 所以**不能**用 `split("#")` 反解，必须整串截前缀。
     */
    const val ACTION_RANDOM = "action.random"
    const val ACTION_PLAY_PREFIX = "action.play:"

    /** 224：黄金回旋（纯菜单特效入口，不新增持久化键）。 */
    const val GOLDEN_SPIN = "golden.spin"

    /** 229：彩蛋图片卡（复用 ImageHost 层，不加 egg 持久化键）。 */
    const val EGG = "egg.show"

    /**
     * 生成小鲸鱼（**永远新增**，到 `CompanionCodec.MAX_COMPANIONS` 为止）。
     *
     * 用户 2026-10-25 方案 A：原来是 `COMPANION = "companion"` 一条切换命令——
     * 有就全退出、没有就生一只。结果菜单点第二次是「把刚生成的那只退掉」，
     * 用户看到的是「只能生一只（第二个点不出来）」，而全屏页走 `pet.SPAWN` 能连生 4 只。
     * 现在拆成两条独立命令，两端语义一致。
     */
    const val COMPANION_SPAWN = "companion.spawn"

    /**
     * 「生成子代理」列表里某一行的命令：`COMPANION_SPAWN_PREFIX + skinId`。
     *
     * 内置形象用 [BUILTIN_SKIN] 这个哨兵（命令是 String，没有"null"可拼）。
     * 与 `ACTION_PLAY_PREFIX` 同一形状：**整串截前缀**，不 split。
     */
    const val COMPANION_SPAWN_PREFIX = "companion.spawn:"

    /** 命令/列表里代表"内置形象"的哨兵（真正的 skinId 是 null）。 */
    const val BUILTIN_SKIN = "builtin"

    /** 从 `companion.spawn:<skinId>` 解出真正的 skinId（内置哨兵 → `null`）。 */
    fun spawnSkinIdOf(command: String): String? {
        val raw = command.removePrefix(COMPANION_SPAWN_PREFIX)
        return if (raw == BUILTIN_SKIN) null else raw
    }

    /** 退出全部小鲸鱼（仅在场上有小鲸鱼时，菜单里才会出现这一项）。 */
    const val COMPANION_EXIT = "companion.exit"

    /** dsh247：**单个**退出当前子代理（与"关闭子代理"=全部 是两件事）。 */
    const val COMPANION_EXIT_ONE = "companion.exit.one"

    /** 停止服务（关掉桌宠）。 */
    const val STOP = "stop"

    /** 喂一碗白饭（阶段1 已实现的真实喂食）。 */
    const val FEED_RICE = "feed.rice"

    /** 只关菜单（子菜单里的「取消」）。 */
    const val CLOSE_MENU = "menu.close"

    /** P3.1：立即说一句碎碎念（手动触发，不受间隔限制）。 */
    const val RAMBLE_SAY = "ramble.say"

    /** P3.1：「选择台词」——打开全屏列表，点哪条播哪条（悬浮窗不做列表，架构铁律①）。 */
    const val RAMBLE_PICK = "ramble.pick"

    /**
     * 子菜单首行的「返回上一级」（dsh233）。
     *
     * 只由 `MenuHost` 自己处理（`machine.back()` + 重画），**不下发给服务**；
     * 与 `CLOSE_MENU` 的区别是：`CLOSE_MENU` 直接关掉整个菜单，这一条只退一层。
     */
    const val BACK_LEVEL = "menu.back"
}

/**
 * 菜单数据源（唯一真源）。顺序按需求固定，跟唱动态项位置固定在「碎碎念之后、动作之前」。
 *
 * **未实现项隐藏策略（v9.0 红线）在这里执行**：只有 `action != PLACEHOLDER` 的项才会被渲染层拿到，
 * 占位项连 View 都不会建，**不显示「待接入」、不置灰、不占位**。
 * 所以「开始跟唱 / 动作 / 表情 / 装扮 / 隐藏 / 第三方插件 / 天气 / 碎碎念」目前一律不在菜单里出现
 * （其中碎碎念、动作、表情是因为子项全未实现而整条隐藏），等各自阶段实现时把 action 换成真实动作即可，
 * 渲染层一行都不用改。
 *
 * 末尾三项（暂停 / 小鲸鱼 / 停止）不在需求-A 的十项里，但它们是**阶段1 就已实现的运行控制**，
 * 原本挂在旧的长按面板上；菜单改版后如果不接进来，用户会直接丢掉这三个入口（功能倒退）。
 */
object MenuCatalog {

    /**
     * 主菜单项，顺序即显示顺序。
     *
     * ⚠️ **这里的 label 全是硬编码中文，不是 `@StringRes` —— 这是有意的，不是漏国际化**
     * （2026-11-28 lead 裁定）：菜单 7 项（喂食/动作/碎碎念/生小鲸鱼/暂停/设置/停止）本来
     * 就都是裸字符串，只把将来新增的某一项（如「生成子代理」/「再来一只」）单独放进
     * `strings_*.xml` 会造成荒谬的不对称，并把"加一个入口"扩大成"菜单层重构"。
     * **所以新增菜单项照旧写硬编码中文 String，和现有 7 项一致**；菜单整体英文化留给将来统一做。
     * 谁要改 `@StringRes`，请先做完整菜单重构（含 `values-en` 的 7 项），不要只改一条。
     *
     * dsh123（用户 2026-11-08 原话）：「顺手优化一下快捷菜单排版，加入动作后的菜单页面应该是——
     * **喂食，动作，碎碎念，生小鲸鱼，暂停/继续**，随后往下滑就可以看到剩下的两个，**设置与停止**。」
     * → 顺序固定为：喂食 → 动作 → 碎碎念 → 生小鲸鱼 → 暂停 → 设置 → 停止（有条件时的"关闭子代理"插在生后面）。
     */
    private val main: List<MenuItem> = listOf(
        MenuItem("feed", "喂食", MenuAction.OPEN_SUBMENU, MenuLevel.FEED),
        // dsh123：动作放在喂食正下方（用户："放置到长按屏幕上桌宠快捷菜单中的喂食下面，碎碎念上面"）。
        MenuItem("action", "动作", MenuAction.OPEN_SUBMENU, MenuLevel.ACTION),
        // 245：黄金回旋移进「动作」二级（用户 2026-12-06：「黄金回旋在长按桌宠菜单丢动作里面」）。
        MenuItem("egg", "彩蛋", MenuAction.COMMAND, command = MenuCommand.EGG),
        MenuItem("ramble", "碎碎念", MenuAction.OPEN_SUBMENU, MenuLevel.RAMBLE, companionVisible = true),
        /**
         * dsh265：**天气预报固定第 6 项**。
         *
         * 用户 2026-12-06 拍板：「回退第 6 项：保持原观感，但用户仍需滚动才能看到」。
         * 262 实验包曾临时放到第 4 项验证过——位置确实是「桌面菜单点不到」的根因。
         * ⚠️ 以后若有人报「点不到天气预报」，**不是功能坏，是位置太深**；改位置前先问用户。
         */
        MenuItem(
            "weather", "天气预报", MenuAction.COMMAND,
            command = MenuCommand.WEATHER_QUERY, needsWeather = true,
        ),
        // 小鲸鱼拆成两条（用户 2026-10-25 方案 A）：生 永远新增、退出 只在有小鲸鱼时出现。
        // dsh271：不再是"点了直接生"——先弹形象列表（含当前形象，选它 = 老行为再复制一只）。
        MenuItem("companion.spawn", "生成子代理", MenuAction.OPEN_SUBMENU, MenuLevel.SKIN,
            command = MenuCommand.COMPANION_SPAWN),
        MenuItem("companion.exit", "关闭子代理", MenuAction.COMMAND,
            command = MenuCommand.COMPANION_EXIT, needsCompanion = true),
        // dsh247：单个退出（用户拍板「退出当前子代理」）——与上面"全部关闭"措辞分开。
        // 母宠菜单：有小鲸鱼时出现（退最后一只）；分身菜单：`companionVisible` 白名单（退长按那只）。
        MenuItem("companion.exit.one", "退出当前子代理", MenuAction.COMMAND,
            command = MenuCommand.COMPANION_EXIT_ONE,
            needsCompanion = true, companionVisible = true),
        // ↓ 运行控制：文案由 MenuHost 按当前状态动态替换（暂停/继续）
        MenuItem("pause", "暂停", MenuAction.COMMAND, command = MenuCommand.PAUSE),
        // ↓ 尾部两项，菜单限高后需要往下滑才能看到（用户指定）
        MenuItem("settings", "设置", MenuAction.OPEN_SETTINGS, companionVisible = true),
        MenuItem("stop", "停止", MenuAction.COMMAND, command = MenuCommand.STOP),
        // 以下都是未实现项，数据源层会被过滤掉；保留定义是为了"这一项规划过"可追溯。
        MenuItem("sing", "开始跟唱", MenuAction.PLACEHOLDER),
        MenuItem("expression", "表情", MenuAction.OPEN_SUBMENU, MenuLevel.EXPRESSION),
        // 全局隐藏要配套「怎么再唤出来」的恢复路径（通知栏/设置页），否则用户会以为桌宠没了。
        // 属于同一补丁一起做，这里先按红线过滤掉，绝不放一个点了没反应的死按钮。
        MenuItem("hide", "隐藏", MenuAction.PLACEHOLDER, companionVisible = true),
        MenuItem("plugin", "第三方插件", MenuAction.PLACEHOLDER),
    )

    /**
     * 物理喂食那一项的用户文案（**单独放一处，用户一句话就能改**）。
     *
     * 2026-11-21 用户最终定的措辞：「那个真的会丢一粒放到地上的吃白饭名字变更为"**喂她吃白饭**"，
     * （这样子用户可以更好分辨出来。）」—— ⚠️ 是「她」不是「它」，这是用户自己的用词，照抄。
     * （更早他还说过「给他改成"吃白饭"就行了」，被这一句覆盖。）
     *
     * ⚠️ 与素材包「主食」分类里那条**也叫「吃白饭」的动画**同名，但语义不同、也不同屏：
     * - 这一项 = **物理喂食**（`spawnRice()`：地上丢一粒饭，宠物走过去吃，吃不到会生气）；
     * - 「喂食 → 主食 → 吃白饭」= **只播一段吃动画**，地上什么都没有。
     * 「喂她吃白饭」这个"喂"字就是为了让两处能分辨开。**不要自作主张加"（丢地上）"之类后缀**。
     */
    const val FEED_RICE_LABEL = "喂她吃白饭"

    /**
     * 喂食二级第一屏：物理喂食 + 四个「只播动画」的分类（分类项在 [feedGroupItems] 里生成）。
     *
     * 「取消」已删除（dsh235，用户 2026-11-21：「喂食的菜单中有个'取消'这看不出来有什么用处」）：
     * 它绑 `CLOSE_MENU`，与"点菜单外面"完全等价；返回键走 `MenuHost.back()`，能逐层退，
     * 比它更好用。**别再把它加回来** —— 一个菜单里有两个"什么都不做、只关掉"的入口，
     * 用户会以为它们不一样。
     */
    private val feed: List<MenuItem> = listOf(
        MenuItem("feed.rice", FEED_RICE_LABEL, MenuAction.COMMAND, command = MenuCommand.FEED_RICE),
    )

    // 动作子菜单不再是静态列表：由 `actionItems(当前形象的动作)` 在渲染时生成（dsh123）。
    private val expression: List<MenuItem> = listOf(
        MenuItem("expression.random", "随机播放", MenuAction.PLACEHOLDER),
        MenuItem("expression.happy", "开心", MenuAction.PLACEHOLDER),
        MenuItem("expression.shy", "害羞", MenuAction.PLACEHOLDER),
        MenuItem("expression.angry", "生气", MenuAction.PLACEHOLDER),
        MenuItem("expression.surprised", "惊讶", MenuAction.PLACEHOLDER),
    )

    private val ramble: List<MenuItem> = listOf(
        // 分身的「碎碎念」子菜单必须真有子项，否则会因为「空壳子菜单」规则被整条隐藏掉。
        // P3.1：「立即说一句」已实现（手动触发，不受间隔限制）。
        // 其余三项是**配置开关**，按架构铁律①留在全屏配置中心，不在这里做。
        MenuItem("ramble.now", "立即说一句", MenuAction.COMMAND,
            command = MenuCommand.RAMBLE_SAY, companionVisible = true),
        // 用户 2026-10-25 清债第 2 条：碎碎念要从「纯随机」扩成「可指定」。
        // 列表本身在全屏配置中心（悬浮窗不许放长列表），这里只做入口。
        MenuItem("ramble.pick", "选择台词", MenuAction.COMMAND,
            command = MenuCommand.RAMBLE_PICK, companionVisible = true),
        MenuItem("ramble.auto", "自动碎碎念", MenuAction.PLACEHOLDER, companionVisible = true),
        MenuItem("ramble.bubble", "气泡显示", MenuAction.PLACEHOLDER, companionVisible = true),
        MenuItem("ramble.voice", "语音播报", MenuAction.PLACEHOLDER, companionVisible = true),
    )

    /**
     * 动作子菜单（dsh123）：**由当前形象的实际动作动态生成**，不是写死的清单。
     *
     * 用户要求「展开之后就可以选择指定动作播放了」。所以首项「随机动作」，之后每个才艺动作一项；
     * `command` 用 `action.play:<clipId>` 承载要播的那一段。
     *
     * 过滤规则复用 `ActionCatalog.select(ACTION)`（调用方传入），**喂食类动作不会出现在这里**——
     * 与「动作列表里不许出现喂食、喂食里不许出现才艺」是同一条红线的两面。
     * 没有可用动作时返回空 → 主菜单的「动作」会因为"空壳子菜单"规则被整条隐藏。
     */
    /**
     * 动作**二级**分类项（dsh233）：用户点「动作」后看到的是 9 个分类，而不是 87 条平铺动作。
     *
     * 只列**真有动作**的分类（空分类整条隐藏，与「空壳子菜单」同一条红线），顺序跟
     * `ActionMenu.groupsFor(ACTION)` 的定稿顺序。
     */
    fun actionGroupItems(actions: List<Pair<String, String>>): List<MenuItem> =
        groupItems(actions, MenuTop.ACTION, MenuLevel.ACTION_CLIPS, "action.group:")

    /**
     * 喂食二级的分类项（dsh233）：「主食 / 节日食品 / 零食与甜品 / 特殊食物」。
     *
     * ★ **设计原则（用户 2026-11-21 的选择 A + 理由 2，务必读）**：这些分类下的动作**只播动画**，
     * **绝不在用户桌面上生成食物实体**。用户的理由原文：
     * 「有一些特殊食物"比如吃年糕，重阳糕等"这些如果点出来会掉到屏幕上这会让用户觉得"**变脏了**"」
     * （他还注明了这是"一些**特殊理解能力的用户**"的感受）。
     *
     * ⇒ **往用户桌面凭空放东西之前，先问一句"这个物体消失前会一直在那儿吗？"会的话，
     * 它就是在往用户屏幕上放垃圾。** 这条不只管食物 —— 将来任何"在桌面生成实体"的想法都要先过这一问。
     * ⇒ 所以**不要**为了"更像真的"给年糕/汤圆/重阳糕做图片实体 —— 那会推翻用户已经做过的决定。
     * 真正的物理喂食只有那一项「[FEED_RICE_LABEL]」（丢饭粒、走过去吃、吃不到生气），保持原样。
     */
    fun feedGroupItems(actions: List<Pair<String, String>>): List<MenuItem> =
        groupItems(actions, MenuTop.FEED, MenuLevel.FEED_CLIPS, "feed.group:")

    /** 「随机动作」（dsh123 起就在，dsh233 后仍然排在动作二级的第一行；**仅当有动作时出现**）。 */
    private fun randomActionItem() = MenuItem(
        "action.random", "随机动作", MenuAction.COMMAND,
        command = MenuCommand.ACTION_RANDOM,
    )

    /**
     * 「黄金回旋」：245 从主菜单移进动作二级（用户 2026-12-06「丢动作里面」）。
     *
     * ⚠️ 它是**静态项**（不依赖动作清单）⇒ 动作二级永远非空、主菜单「动作」常驻；
     * 没装动作的用户也能玩它（用户选 A）。位置固定在「随机动作」下一行。
     */
    private fun goldenSpinItem() = MenuItem(
        "golden_spin", "黄金回旋", MenuAction.COMMAND,
        command = MenuCommand.GOLDEN_SPIN,
    )

    /** 按 `MenuTop` 把当前可用动作切成"有动作的分类"（空分类整条隐藏，顺序跟定稿表）。 */
    private fun groupItems(
        actions: List<Pair<String, String>>,
        top: MenuTop,
        target: MenuLevel,
        idPrefix: String,
    ): List<MenuItem> {
        val order = ActionMenu.groupsFor(top).map { it.name }
        val names = LinkedHashMap<String, Int>()
        for ((_, name) in actions) {
            val group = ActionMenu.classify(name)
            if (group.top != top) continue
            names[group.name] = (names[group.name] ?: 0) + 1
        }
        return names.keys
            .sortedBy { name -> order.indexOf(name).let { if (it < 0) Int.MAX_VALUE else it } }
            .map { name ->
                MenuItem(
                    id = "$idPrefix$name",
                    label = name,
                    action = MenuAction.OPEN_SUBMENU,
                    submenu = target,
                    group = name,
                )
            }
    }

    /**
     * 喂食三级：该分类下的喂食动作，点一条 = `action.play:<clipId>`（**只播动画，不生成食物实体**，
     * 理由见 [feedGroupItems] 的注释）。
     */
    fun feedItems(actions: List<Pair<String, String>>, group: String?): List<MenuItem> {
        val picked = actions.filter { ActionMenu.classify(it.second).name == group }
        return picked.map { (clipId, name) ->
            MenuItem(
                id = "feed.play:$clipId",
                label = name,
                action = MenuAction.COMMAND,
                command = MenuCommand.ACTION_PLAY_PREFIX + clipId,
            )
        }
    }

    /**
     * 动作**三级**列表（dsh233）：[group] 为 null 时给全部动作（旧行为，随机动作在最前），
     * 非 null 时只给该分类的动作（随机动作不再出现 —— 到三级的人已经知道要哪一类了）。
     *
     * 点一条 = `action.play:<clipId>`，`MenuHost` 按「普通项点了就关」先关菜单再下发命令，
     * 所以**播完不需要额外返回逻辑**（用户 2026-11-21：菜单的意图是"赶紧播一个"，不是连播）。
     */
    fun actionItems(actions: List<Pair<String, String>>, group: String? = null): List<MenuItem> {
        val picked = if (group == null) {
            actions
        } else {
            actions.filter { ActionMenu.classify(it.second).name == group }
        }
        if (group == null && picked.isEmpty()) return emptyList()
        return buildList {
            if (group == null) {
                add(
                    MenuItem(
                        "action.random", "随机动作", MenuAction.COMMAND,
                        command = MenuCommand.ACTION_RANDOM,
                    ),
                )
            }
            picked.forEach { (clipId, name) ->
                add(
                    MenuItem(
                        id = "action.play:$clipId",
                        label = name,
                        action = MenuAction.COMMAND,
                        command = MenuCommand.ACTION_PLAY_PREFIX + clipId,
                    ),
                )
            }
        }
    }

    private fun source(
        level: MenuLevel,
        actionClips: List<Pair<String, String>> = emptyList(),
        feedClips: List<Pair<String, String>> = emptyList(),
        actionGroup: String? = null,
        skins: List<Pair<String?, String>> = emptyList(),
    ): List<MenuItem> = when (level) {
        MenuLevel.MAIN -> main
        // 二级：物理喂食 + 4 个「只播动画」分类（用户 2026-11-21 选 A）
        MenuLevel.FEED -> feed + feedGroupItems(feedClips)
        MenuLevel.FEED_CLIPS -> feedItems(feedClips, actionGroup)
        // 二级：随机动作（仅当有动作时）+ 黄金回旋（**始终有**）+ 9 个分类。
        // 245：黄金回旋在动作二级的「随机动作」下一行（用户 2026-12-06）；它是静态项 ⇒
        // 「动作」不再因空壳规则隐藏 —— 没装动作的用户也要能玩黄金回旋（用户选 A）。
        MenuLevel.ACTION -> buildList {
            val categories = actionGroupItems(actionClips)
            if (categories.isNotEmpty()) add(randomActionItem())
            add(goldenSpinItem())
            addAll(categories)
        }
        MenuLevel.ACTION_CLIPS -> actionItems(actionClips, actionGroup)
        MenuLevel.EXPRESSION -> expression
        MenuLevel.RAMBLE -> ramble
        // dsh271：形象列表由**服务当前可选的**形象动态生成（内置排第一，然后各已装形象）。
        // 含当前形象：选它 = 老行为"再复制一只同形象"。
        MenuLevel.SKIN -> skins.ifEmpty { listOf(null to "内置形象") }.map { (skinId, name) ->
            MenuItem(
                id = "companion.skin:${skinId ?: MenuCommand.BUILTIN_SKIN}",
                label = name,
                action = MenuAction.COMMAND,
                command = MenuCommand.COMPANION_SPAWN_PREFIX +
                    (skinId ?: MenuCommand.BUILTIN_SKIN),
            )
        }
        // 压栈子页（插件/天气/设置）由各自的页面负责，菜单层不提供列表。
        MenuLevel.PLUGIN, MenuLevel.WEATHER, MenuLevel.SETTINGS -> emptyList()
    }

    /**
     * 渲染层唯一入口。
     *
     * 除了「未实现项过滤」和「分身过滤」，这里还挡掉一类空壳：**子项全被过滤掉的子菜单**
     * （例如阶段2 骨架期「喂食」下面全是占位项，那「喂食」本身就不该出现，
     * 否则用户点进去会看到一个空列表）。需求原文「未实现项不建 View、不占位」落到数据层就是这个。
     *
     * @param companion 分身菜单只显示三项
     * @param includePlaceholders 骨架期 true（显示占位项供验收）；业务接入后 false
     * @param hasCompanion 场上是否已有小鲸鱼：决定 [MenuItem.needsCompanion] 的项出不出现
     */
    fun items(
        level: MenuLevel,
        companion: Boolean,
        includePlaceholders: Boolean,
        hasCompanion: Boolean = false,
        /** dsh241：天气功能开关（总开关 + 菜单开关都开才为 true）——只影响 `needsWeather` 项。 */
        weatherOn: Boolean = false,
        /** dsh247：长按的那一只本身是分身（"退出当前子代理"只看这个）。 */
        anchorCompanion: Boolean = false,
        /** dsh123：当前形象的才艺动作（id → 显示名），只有动作层用得到。 */
        actionClips: List<Pair<String, String>> = emptyList(),
        /** dsh233：三级动作列表要列哪个分类（[MenuLevel.ACTION_CLIPS] / [MenuLevel.FEED_CLIPS] 用）。 */
        actionGroup: String? = null,
        /** dsh233：当前形象的**喂食**动作（二级分类与三级列表用）。 */
        feedClips: List<Pair<String, String>> = emptyList(),
        /** dsh271：可选形象（内置在前，`null` = 内置）+ 显示名，只有 [MenuLevel.SKIN] 用得到。 */
        skins: List<Pair<String?, String>> = emptyList(),
    ): List<MenuItem> =
        source(level, actionClips, feedClips, actionGroup, skins).filter { item ->
            val allowed = (includePlaceholders || item.implemented) &&
                (!companion || item.companionVisible) &&
                (!item.needsCompanion || hasCompanion) &&
                (!item.needsWeather || weatherOn) &&
                (!item.anchorCompanionOnly || anchorCompanion)
            allowed && hasVisibleChildren(item, companion, includePlaceholders, hasCompanion,
                actionClips, feedClips, skins)
        }

    /** 子菜单在没有可见子项时整体隐藏（避免空壳）。 */
    private fun hasVisibleChildren(
        item: MenuItem,
        companion: Boolean,
        includePlaceholders: Boolean,
        hasCompanion: Boolean,
        actionClips: List<Pair<String, String>> = emptyList(),
        feedClips: List<Pair<String, String>> = emptyList(),
        skins: List<Pair<String?, String>> = emptyList(),
    ): Boolean {
        val sub = item.submenu ?: return true
        // 分类项要按它自己的 group 去问"这个分类下有动作吗"，否则三级永远算成空壳。
        // 用命名参数：`items()` 的可选参数会继续增加，位置传参会静默错位（dsh241 真踩过）。
        return items(
            level = sub,
            companion = companion,
            includePlaceholders = includePlaceholders,
            hasCompanion = hasCompanion,
            actionClips = actionClips,
            actionGroup = item.group,
            feedClips = feedClips,
            skins = skins,
        ).isNotEmpty()
    }

    /**
     * 被过滤掉的项，用于按需求「记录一条日志（itemId、原因）」。
     *
     * 直接取「全量 − 实际渲染」的差集，这样未实现、分身不可见、空壳子菜单三类原因都能被枚举到，
     * 不会因为将来新增过滤规则而漏记。
     */
    fun hidden(
        level: MenuLevel,
        companion: Boolean,
        hasCompanion: Boolean = false,
        actionClips: List<Pair<String, String>> = emptyList(),
    ): List<MenuItem> {
        val shown = items(level, companion, includePlaceholders = false,
            hasCompanion = hasCompanion, actionClips = actionClips)
            .mapTo(HashSet()) { it.id }
        return source(level, actionClips).filter { it.id !in shown }
    }

    /** 某个菜单项被隐藏的原因（写日志用）。 */
    fun hiddenReason(item: MenuItem, companion: Boolean, hasCompanion: Boolean = false): String = when {
        companion && !item.companionVisible -> "companion"
        item.needsCompanion && !hasCompanion -> "no-companion"
        !item.implemented -> "not-implemented"
        else -> "empty-submenu"
    }

    /** 标题（骨架期直接显示层级名，P2.2 换成资源字符串）。三级显示分类名才知道自己在哪。 */
    fun title(level: MenuLevel, group: String? = null): String = when (level) {
        MenuLevel.MAIN -> "菜单"
        MenuLevel.FEED -> "喂食"
        MenuLevel.FEED_CLIPS -> group ?: "喂食"
        MenuLevel.ACTION -> "动作"
        MenuLevel.ACTION_CLIPS -> group ?: "动作"
        MenuLevel.EXPRESSION -> "表情"
        MenuLevel.RAMBLE -> "碎碎念"
        // dsh271：列表标题随状态变（无分身「生成子代理」/ 已有分身「再来一只」），由 MenuHost 覆盖。
        MenuLevel.SKIN -> "生成子代理"
        MenuLevel.PLUGIN -> "第三方插件"
        MenuLevel.WEATHER -> "天气"
        MenuLevel.SETTINGS -> "设置"
    }
}

/**
 * 菜单状态机（纯逻辑，`MenuStateTest` 钉死）。
 *
 * 需求里三条容易写错的规则，全部在这里表达：
 * 1. 入场动画期间（[MenuPhase.ENTERING]）菜单项**不可点**，此时点击 = 打断并关闭；
 * 2. 只有进入 [MenuPhase.FROZEN] 才允许点项；
 * 3. 系统返回键层级回退，顶层再返回才关闭。
 */
class MenuMachine {

    var state: MenuState = MenuState()
        private set

    /** 打开菜单。只有完全关闭时才能打开，避免重复入场。 */
    fun open(companion: Boolean, level: MenuLevel = MenuLevel.MAIN): Boolean {
        if (state.phase != MenuPhase.CLOSED) return false
        // dsh275：允许**直接开到某个子层**（「快捷操作」卡片的「生成子代理」按钮要一下弹出形象列表，
        // 而不是先弹主菜单让用户再点一次）。`back()` 从子层回退仍走原有规则。
        state = MenuState(MenuPhase.ENTERING, level, companion)
        return true
    }

    /** 入场动画播完 → 可交互。 */
    fun entered(): Boolean {
        if (state.phase != MenuPhase.ENTERING) return false
        state = state.copy(phase = MenuPhase.FROZEN)
        return true
    }

    fun close(): Boolean {
        if (state.phase == MenuPhase.CLOSED) return false
        state = MenuState()
        return true
    }

    /** 进入子菜单（只在可交互态允许）。[group] 只对三级动作列表有意义（dsh233）。 */
    fun push(level: MenuLevel, group: String? = null): Boolean {
        if (state.phase != MenuPhase.FROZEN || level == MenuLevel.MAIN) return false
        state = state.copy(level = level, group = group)
        return true
    }

    /**
     * 返回键：三级 → 二级 → 主菜单 → 关闭（dsh233 起多一层）。
     *
     * 三级回二级时必须**清掉 group**，否则再进另一个分类会带着上一个分类的过滤条件。
     */
    fun back(): Boolean {
        if (state.phase == MenuPhase.CLOSED) return false
        if (state.level != MenuLevel.MAIN) {
            val up = when (state.level) {
                MenuLevel.ACTION_CLIPS -> MenuLevel.ACTION
                MenuLevel.FEED_CLIPS -> MenuLevel.FEED
                else -> MenuLevel.MAIN
            }
            state = state.copy(level = up, group = null)
            return true
        }
        state = MenuState()
        return true
    }

    /** 拖拽/锁屏/隐藏等打断事件：无条件关闭。 */
    fun interrupt() {
        state = MenuState()
    }

    /** 现在能不能点菜单项。 */
    val acceptsItems: Boolean get() = state.phase == MenuPhase.FROZEN
}

/** 菜单当前状态快照。 */
data class MenuState(
    val phase: MenuPhase = MenuPhase.CLOSED,
    val level: MenuLevel = MenuLevel.MAIN,
    val companion: Boolean = false,
    /** 三级动作列表当前选的分类名（dsh233）；其它层级为 null。 */
    val group: String? = null,
) {
    val isOpen: Boolean get() = phase != MenuPhase.CLOSED
}
