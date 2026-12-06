package com.bigfish.dshpet

import com.bigfish.dshpet.diag.diagAddView
import com.bigfish.dshpet.diag.diagRemoveView
import android.app.Service
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import com.bigfish.dshpet.ui.PetTheme
import com.bigfish.dshpet.ui.menu.MenuCard
import com.bigfish.dshpet.ui.menu.MIN_ROWS_SUBLEVEL

/**
 * 菜单的**窗口宿主**：遮罩层 + 卡片层两层窗口（用户 2026-10-25 批准的阶段2 计划 §2.1）。
 *
 * 为什么是两层：
 * - 遮罩层铺满全屏、只负责「卡外点击 = 关闭」「卡外滑动 = 关闭」；
 * - 卡片层只占内容大小，尺寸上限来自 [SafeArea]（竖屏 70% / 横屏 60%），
 *   位置由可用区域算出，**保证不压到状态栏、导航栏、挖孔**。
 * 卡片层去掉了 `FLAG_NOT_FOCUSABLE`：需求要求系统返回键能层级回退，不拿焦点收不到返回键。
 *
 * 两层都带 `FLAG_LAYOUT_IN_SCREEN`：不加的话 `LayoutParams.y` 是相对「去掉状态栏的 app 区域」的，
 * 真机实测卡片会比算出来的位置**低一个状态栏高度**（1080×2412 / 状态栏 96px 时正好偏低 96px）。
 *
 * 悬浮窗里跑 Compose 需要手动补齐三个 owner（Activity 里是现成的，Service 里没有）。
 */
/** dsh260：菜单无操作自动关闭时长（用户 2026-12-06 从 5 秒改为 10 秒：够播完一整个浮空动作）。 */
private const val AUTO_CLOSE_MS = 10_000L

internal class MenuHost(
    private val service: Service,
    private val windows: WindowManager,
    private val onOpenSettings: () -> Unit,
    private val onCommand: (String) -> Unit,
    /** 菜单真的弹出来之后的回调（P2.4：互动池的「菜单」台词靠它触发）。 */
    private val onOpened: () -> Unit = {},
    /**
     * 菜单**关闭**时的回调，不管走哪条路（点窗口外 / 返回键 / 点某一项 / 服务主动 / 打断）。
     *
     * 参数是**关闭原因**（dsh237）：`outside` / `back` / `item` / `interrupt` / `reopen` / `service`。
     * 用户 2026-10-25 问题 4 要求这里的解冻必须配对；现在多带一个原因，
     * 是为了让"菜单自己关了"这类报告能在 `grep "menu closed:"` 里一句话定位。
     */
    private val onClosed: (String) -> Unit = {},
) {

    /**
     * 打开菜单那一刻的服务侧状态，只用来决定文案：
     * 暂停中显示「继续」、已有小鲸鱼时显示「退出小鲸鱼」。
     */
    data class Snapshot(
        val paused: Boolean = false,
        val hasCompanion: Boolean = false,
        /** dsh241：天气功能开着且允许菜单入口 —— 决定「天气预报」项出不出现。 */
        val weatherOn: Boolean = false,
        /** dsh247：长按的那一只本身是分身 —— 决定「退出当前子代理」出不出现。 */
        val anchorCompanion: Boolean = false,
        /**
         * dsh271：「生成子代理」列表的候选形象（`null` = 内置），内置排第一。
         *
         * 由服务从 `SkinStore` 现取，菜单层不自己拼 —— 否则会与形象列表页出现两套真源。
         */
        val skins: List<Pair<String?, String>> = emptyList(),
        /**
         * `dsh285` C3：**打开菜单的那一只**形象的动作清单（原始清单，未过滤）。
         *
         * 为什么放进快照而不是让菜单去读 `PetRuntime.actionClips`：那个 StateFlow 的语义是
         * "当前正在编辑的形象"（设置页锚点），而菜单打开的是**这一只**，可能是别的形象。
         * 由服务在 `showActions(petId)` 里用 `runtimeFor(petId, handle.skinId)` 现取传进来
         * —— 单一真源仍是形象包，菜单层不自己拼。
         */
        val clips: List<com.bigfish.dshpet.actions.ActionClip> = emptyList(),
    )

    private val machine = MenuMachine()
    private val handler = Handler(Looper.getMainLooper())

    /** dsh247：菜单 5 秒无操作自动关闭；任何触摸/点击重置。 */
    private val autoCloseRunner = Runnable { close("timeout") }

    private fun armAutoClose() {
        handler.removeCallbacks(autoCloseRunner)
        handler.postDelayed(autoCloseRunner, AUTO_CLOSE_MS)
    }

    /** 任何触摸（点击/滑动）都重置计时；菜单没开时不排。 */
    private fun resetAutoClose() {
        if (isOpen) armAutoClose()
    }

    /** 渲染态。放在 composition 之外创建，更新它会触发 recompose。 */
    private val ui = mutableStateOf(MenuUi("", emptyList()))

    private var card: MenuCardView? = null
    private var owner: MenuOwner? = null
    private var snapshot = Snapshot()

    /** 桌宠当前的屏幕矩形（菜单贴着它摆，用户 2026-10-25 真机反馈）。 */
    private var anchor: SafeRect? = null

    /** 供 dumpsys 取证的实测值。 */
    private var usable = SafeRect(0, 0, 0, 0)
    private var cap = CardSize(0, 0)
    private var cardPx = 0 to 0
    private var itemCount = 0

    val isOpen: Boolean get() = machine.state.isOpen

    /**
     * 窗口**真的挂着**吗（`card != null`）。
     *
     * 与 [isOpen] 是两个独立证据：`isOpen` 是状态机说"逻辑开着"，这个是"窗口在 WindowManager 里"。
     * 审计日志要判"菜单本来是开的"，**两个都要**（只用一个会漏掉一整类情况）——
     * 服务侧的 `menuWasOpen` 就是 `isOpen || isAttached`。
     */
    val isAttached: Boolean get() = card != null

    // ---- 生命周期 ---------------------------------------------------------

    /**
     * 打开菜单。
     *
     * @param companion 分身菜单只显示「设置」等分身可见项
     * @param anchor 桌宠当前的**屏幕**矩形；菜单贴着它上沿弹，不再是屏幕中央
     */
    fun open(
        companion: Boolean,
        state: Snapshot = Snapshot(),
        anchor: SafeRect? = null,
        startLevel: MenuLevel = MenuLevel.MAIN,
    ): Boolean {
        if (isOpen) close("reopen")
        snapshot = state
        this.anchor = anchor
        if (!machine.open(companion, startLevel)) return false
        logHiddenItems()
        val attached = attach()
        // 只在真的露出之后才回调，否则等于「菜单没开却说了菜单台词」。
        if (attached) {
            onOpened()
            armAutoClose()
        }
        return attached
    }

    /**
     * 关菜单。[reason] 只用于**审计日志**（dsh237）：`outside` / `back` / `item` /
     * `interrupt` / `reopen` / `service`。
     *
     * 为什么要带：菜单有 9 个服务侧调用点 + 自关 + 销毁三条来源，用户报"菜单自己关了"
     * 时，日志里必须能一句话定位到**是哪条手势/哪条路径**关的。
     */
    fun close(reason: String = "service") {
        lastCloseReason = reason
        handler.removeCallbacks(autoCloseRunner)
        if (!machine.state.isOpen && card == null) {
            machine.close()
            onClosed(reason)
            return
        }
        machine.close()
        detach()
        onClosed(reason)
    }

    /** 上一次关闭的原因（服务侧在 `onClosed` 里拿同一份，这里留作 dump/日志对照）。 */
    var lastCloseReason: String = ""
        private set

    /** 拖拽/锁屏等打断事件。 */
    fun interrupt() {
        if (isOpen) close("interrupt")
    }

    /** 返回键：先回主菜单，主菜单再返回才关闭。 */
    fun back() {
        if (!machine.back()) return
        if (machine.state.isOpen) {
            syncUi()
        } else {
            detach()
            onClosed("back")
        }
    }

    // ---- 窗口装配 ---------------------------------------------------------

    private fun metrics(): Triple<SafeRect, CardSize, Float> {
        val metrics = windows.currentWindowMetrics
        val bounds = metrics.bounds
        val insets = metrics.windowInsets.getInsets(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
        )
        val safeInsets = SafeInsets(insets.left, insets.top, insets.right, insets.bottom)
        val portrait = SafeArea.isPortrait(bounds.width(), bounds.height())
        val area = SafeArea.usable(bounds.width(), bounds.height(), safeInsets)
        val size = SafeArea.maxCard(bounds.width(), bounds.height(), safeInsets, portrait)
        return Triple(area, size, service.resources.displayMetrics.density)
    }

    private fun attach(): Boolean {
        val (area, size, density) = metrics()
        usable = area
        cap = size

        val maxWidthDp = (size.width / density).dp
        val maxHeightDp = (size.height / density).dp

        // Compose 1.8 的 ComposeView 是 final，不能继承；AbstractComposeView 才是给自定义宿主用的基类。
        val cardView = MenuCardView(service) {
            val state = ui.value
            MenuCard(
                title = state.title,
                items = state.items,
                maxWidth = maxWidthDp,
                maxHeight = maxHeightDp,
                minRows = state.minRows,
                listKey = state.listKey,
                onItem = { item ->
                    resetAutoClose()
                    onItem(item)
                },
                onInteract = { resetAutoClose() },
            )
        }.apply {
            onBackPressed = { back() }
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            // 注意：这里**不再**用 View 层 alpha 来"先隐形" —— View alpha 挡不住窗口合成，
            // 实测仍会在正确位置出现前一帧闪现在左上角（用户 2026-11-21 报"瞬间弹一下"）。
            // 真正的开关是窗口 alpha（见 cardParams.alpha = 0f）。
        }.apply {
            // 点到菜单窗口外：系统给一次 ACTION_OUTSIDE（靠 FLAG_WATCH_OUTSIDE_TOUCH）。
            // 返回 true 表示"这个事件我处理了"，避免它继续往下走被当成普通点击。
            setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                    close("outside")
                    true
                } else {
                    false
                }
            }
        }

        // 悬浮窗里没有 Activity，也没有现成的 LifecycleOwner/SavedStateRegistryOwner，
        // Compose 缺这三个 owner 会在 onAttachedToWindow 直接抛异常。见 ComposeOwnerInstaller 的说明：
        // 这三个类在 Kotlin 侧解析不到，所以用 Java 包了一层。
        val lifeOwner = MenuOwner()
        lifeOwner.start()
        owner = lifeOwner
        ComposeOwnerInstaller.install(cardView, lifeOwner, lifeOwner, lifeOwner)

        val cardParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // 不加 FLAG_NOT_FOCUSABLE：要收返回键。
            //
            // ⚠️ 这里**不再有全屏遮罩窗**（dsh203）。旧实现先 addView 一个 MATCH_PARENT 的
            // 透明可点 View 来"点空白关菜单"，那是一个**全屏可触摸 overlay** —— 正是
            // ColorOS / realme UI 弹「正在当前页面悬浮显示，可能造成部分操作无响应」的
            // 最典型形状（用户 2026-11-21 报 GT8 上很容易触发）。
            // 现在改成：菜单窗口自己带 FLAG_WATCH_OUTSIDE_TOUCH，点到窗口外时系统给我们
            // 一个 ACTION_OUTSIDE，用它关菜单。少一个全屏窗口，而且底层 App 的点击不再被吞。
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = area.left
            y = area.top
            // 窗口 alpha：合成阶段就不可见。定位成功后 placeCard() 会把它改成 1f。
            alpha = 0f
        }

        return try {
            windows.diagAddView(cardView, cardParams)
            card = cardView
            syncUi()
            // 卡片实测尺寸出来后再定位（内容不足时卡片比上限矮，不能按上限摆）。
            cardView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                cardPx = cardView.measuredWidth to cardView.measuredHeight
                placeCard(cardParams)
                // Compose 内容可能在同一次布局里继续长高（LazyColumn 第二批条目），下一帧再校一次。
                cardView.post { placeCard(cardParams) }
            }
            // 入场动画时长内不可点（需求：入场期间点击 = 打断并关闭）。
            handler.postDelayed({ if (machine.entered()) syncUi() }, ENTRANCE_MS)
            true
        } catch (e: RuntimeException) {
            detach()
            false
        }
    }

    private fun placeCard(params: WindowManager.LayoutParams) {
        val view = card ?: return
        if (cardPx.first <= 0 || cardPx.second <= 0) return
        val density = service.resources.displayMetrics.density
        val pet = anchor
        val (x, y) = if (pet != null) {
            // 贴着桌宠：底边在桌宠上沿之上 GAP_DP，水平与桌宠中心对齐。
            SafeArea.anchorAbove(usable, pet, cardPx.first, cardPx.second, (GAP_DP * density).toInt())
        } else {
            // 拿不到桌宠矩形的兜底（正常路径不会走到）
            SafeArea.centerIn(usable, cardPx.first, cardPx.second)
        }
        params.x = x
        params.y = y
        // 位置与不透明度**在同一次 updateViewLayout 里落**：分成两次的话，
        // 中间那一帧就是"新位置 + 旧 alpha"，或者"旧位置 + 新 alpha" —— 都是可见的闪。
        params.alpha = 1f
        try {
            windows.updateViewLayout(view, params)
        } catch (e: RuntimeException) {
            // 窗口已被移除，忽略
        }
    }

    private fun detach() {
        handler.removeCallbacksAndMessages(null)
        card?.let { runCatching { windows.diagRemoveView(it) } }
        card = null
        owner?.stop()
        owner = null
        anchor = null
        cardPx = 0 to 0
        itemCount = 0
    }

    // ---- 交互 -------------------------------------------------------------

    private fun syncUi() {
        val state = machine.state
        // includePlaceholders 恒为 false：未实现项在数据源就被过滤，渲染层拿不到（v9.0 红线）。
        // dsh123：动作层按当前形象的才艺动作**动态生成**（喂食类已被 ActionCatalog 过滤掉）。
        val actionClips = com.bigfish.dshpet.actions.ActionCatalog
            .select(snapshot.clips, com.bigfish.dshpet.actions.ActionPurpose.ACTION)
            .map { it.id to it.name }
        // dsh233：喂食二级/三级要用的同类列表（只播动画，不生成食物实体）。
        val feedClips = com.bigfish.dshpet.actions.ActionCatalog
            .select(snapshot.clips, com.bigfish.dshpet.actions.ActionPurpose.FEEDING)
            .map { it.id to it.name }
        val rows = MenuCatalog.items(
            level = state.level,
            companion = state.companion,
            includePlaceholders = false,
            hasCompanion = snapshot.hasCompanion,
            weatherOn = snapshot.weatherOn,
            anchorCompanion = snapshot.anchorCompanion,
            actionClips = actionClips,
            actionGroup = state.group,
            feedClips = feedClips,
            skins = snapshot.skins,
        ).map { it.copy(label = labelOf(it)) }
        // dsh233：子菜单首行「返回上一级」（用户点它 = 退一层，不是关整个菜单）。
        // 只在有上级的层级加，主菜单不需要。
        val items = if (state.level == MenuLevel.MAIN) {
            rows
        } else {
            listOf(
                MenuItem("menu.back.level", "返回上一级", MenuAction.COMMAND, command = MenuCommand.BACK_LEVEL),
            ) + rows
        }
        itemCount = items.size
        ui.value = MenuUi(
            // dsh271：形象列表的标题随状态变（无分身「生成子代理」/ 已有分身「再来一只」）。
            title = if (state.level == MenuLevel.SKIN) {
                if (snapshot.hasCompanion) "再来一只" else "生成子代理"
            } else {
                MenuCatalog.title(state.level, state.group)
            },
            items = items,
            // 二级/三级给一个 3 行的最小高度，理由见 MenuCard.minRows 的注释。
            minRows = if (state.level == MenuLevel.MAIN) 0 else MIN_ROWS_SUBLEVEL,
            // 换层级换一个列表状态，否则会继承上一层的滚动位置（实测「返回上一级」被顶出视野）。
            listKey = state.level to state.group,
        )
    }

    /** 少数项的文案取决于当前状态（暂停/继续）。小鲸鱼已拆成两条固定文案的命令。 */
    private fun labelOf(item: MenuItem): String = when (item.command) {
        MenuCommand.PAUSE -> if (snapshot.paused) "继续" else "暂停"
        // dsh271：用户原话「场上还没存在分身的时候，应该为"生成子代理"，存在的时候为"再来一只"」。
        MenuCommand.COMPANION_SPAWN -> if (snapshot.hasCompanion) "再来一只" else "生成子代理"
        else -> item.label
    }

    private fun onItem(item: MenuItem) {
        // 入场期间点任何项 = 打断并关闭，不执行该项（需求原文）。
        if (!machine.acceptsItems) {
            close("item")
            return
        }
        when (item.action) {
            MenuAction.OPEN_SUBMENU -> {
                val level = item.submenu ?: return
                // dsh233：分类项要把它自己的分类名带进三级，否则三级列不出该类动作。
                if (machine.push(level, item.group)) syncUi()
            }

            MenuAction.OPEN_SETTINGS -> {
                close("item")
                onOpenSettings()
            }

            MenuAction.COMMAND -> {
                val command = item.command ?: return
                // dsh233：「返回上一级」只退一层，不关菜单、也不下发给服务。
                if (command == MenuCommand.BACK_LEVEL) {
                    if (machine.back()) syncUi()
                    return
                }
                // 「取消」只关菜单；其余命令按需求「普通项点了就关」先关再执行。
                close("item")
                if (command != MenuCommand.CLOSE_MENU) onCommand(command)
            }

            // 全局隐藏要配套「怎么再唤出来」的恢复路径，属下一补丁；
            // 当前 hide 项在数据源里是 PLACEHOLDER，渲染层根本拿不到它，这个分支到不了。
            MenuAction.HIDE -> close("item")

            MenuAction.PLACEHOLDER -> Unit
        }
    }

    /** 需求：未实现项必须记一条日志（itemId、原因），便于排查「为什么菜单里没有它」。 */
    private fun logHiddenItems() {
        val state = machine.state
        val actionClips = com.bigfish.dshpet.actions.ActionCatalog
            .select(snapshot.clips, com.bigfish.dshpet.actions.ActionPurpose.ACTION)
            .map { it.id to it.name }
        MenuCatalog.hidden(state.level, state.companion, actionClips = actionClips).forEach { item ->
            android.util.Log.i(TAG, "menu item hidden: ${item.id} reason=${MenuCatalog.hiddenReason(item, state.companion)}")
        }
    }

    // ---- 诊断 -------------------------------------------------------------

    /**
     * 一行 dump，便于任何手感/布局回归直接取数：
     * `menu=open phase:FROZEN level:MAIN companion:false items:5 cap:756x1621 card:648x1152 overflow:false`
     */
    fun debugSummary(): String = buildString {
        append("menu=")
        append(if (isOpen) "open" else "closed")
        if (isOpen) {
            append(" phase:").append(machine.state.phase)
            append(" level:").append(machine.state.level)
            append(" companion:").append(machine.state.companion)
            append(" items:").append(itemCount)
            append(" cap:").append(cap.width).append('x').append(cap.height)
            append(" card:").append(cardPx.first).append('x').append(cardPx.second)
            // 等于上限 = 内容被夹到上限，也就是内部可滚动（用 > 会漏报这种情况）。
            append(" overflow:").append(cardPx.second >= cap.height && cap.height > 0)
            append(" maxH:").append(cap.height)
        }
    }

    private data class MenuUi(
        val title: String,
        val items: List<MenuItem>,
        val minRows: Int = 0,
        val listKey: Any = Unit,
    )

    /**
     * 悬浮窗里的「宿主 owner」：服务不是 Activity，Compose 需要这三个接口的实现才能挂上去。
     * 用 [ComposeOwnerInstaller]（Java）把它们装到卡片 View 上。
     */
    private class MenuOwner : LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {
        private val registry = LifecycleRegistry(this)
        private val controller = SavedStateRegistryController.create(this)
        private val store = ViewModelStore()

        override val lifecycle: Lifecycle get() = registry
        override val savedStateRegistry: SavedStateRegistry get() = controller.savedStateRegistry
        override val viewModelStore: ViewModelStore get() = store

        fun start() {
            controller.performAttach()
            controller.performRestore(null)
            registry.currentState = Lifecycle.State.RESUMED
        }

        fun stop() {
            registry.currentState = Lifecycle.State.DESTROYED
            store.clear()
        }
    }

    private class MenuCardView(
        context: Context,
        private val body: @Composable () -> Unit,
    ) : AbstractComposeView(context) {

        var onBackPressed: (() -> Unit)? = null

        @Composable
        override fun Content() {
            // 1-c-1：**给悬浮菜单套主题**。原来这里是裸调 `body()`，
            // 菜单因此没有 MaterialTheme —— 涟漪色是 Compose 默认的黑色（深色卡上等于看不见），
            // 文字样式也拿不到字号梯度。`AbstractComposeView` 就是给自定义宿主用的，
            // 套主题不需要 Activity，也不需要改窗口结构。
            PetTheme { body() }
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                if (event.action == KeyEvent.ACTION_UP) onBackPressed?.invoke()
                return true
            }
            return super.dispatchKeyEvent(event)
        }
    }

    private companion object {
        const val TAG = "PetMenu"

        /** 入场期间不可点，与 Compose 侧的淡入时长一致。 */
        const val ENTRANCE_MS = 160L

        /** 卡片底边与桌宠上沿之间的缝隙。 */
        const val GAP_DP = 10f
    }
}