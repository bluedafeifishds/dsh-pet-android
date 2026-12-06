package com.bigfish.dshpet

import com.bigfish.dshpet.diag.diagAddView
import com.bigfish.dshpet.diag.diagRemoveView
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.widget.LinearLayout
import android.widget.TextView

/**
 * 灵动岛宿主（P4 模块 3）。
 *
 * **独立窗口 + 独立 View，叠在所有桌宠窗口之上**。它和那只「局部穿透底座」是
 * 两套完全无关的东西：这里既不去读也不去改宠物的 `contentInsets`，窗口本身就是
 * 一个自洽的小方块，触摸区天然只覆盖它自己（用户红线：绝不动穿透底座）。
 *
 * 尺寸和位置全部按 density 换算，横竖屏切换由 [relayout] 重算 —— 不写死任何像素。
 */
internal class IslandHost(
    private val context: Context,
    private val windows: WindowManager,
    /**
     * 这个 `windows` 是否来自**无障碍服务**（窗口会挂到 `WindowToken{type=2032}` 上）。
     *
     * 2026-11-20 三组对照实测（`dumpsys window windows`，同一段代码只变创建者）：
     * - 无障碍的 `WindowManager` ⇒ 令牌 `type=2032` ⇒ 排在 **StatusBar 之上**，盖得住、
     *   **触摸也照常收到**（用户手指点它变红）；
     * - 应用自身的 ⇒ 令牌 `type=2038` ⇒ 排在 StatusBar 之下，**被压住且点不到**
     *   （用户实测原话「在状态栏下面且点不到」）。
     *
     * 两者 `LayoutParams.type` 都写 2038 —— **决定层级的是令牌类型，不是 LayoutParams**。
     */
    private val embeddedInStatusBar: Boolean = false,
) {

    private val machine = IslandMachine()

    /**
     * 岛窗口的类型。用户 2026-10-25 要求先试 `TYPE_SYSTEM_ALERT`(2003) 看能不能压过状态栏。
     *
     * 注意：AOSP 自 Android 8 起把 2003 归到 `TYPE_APPLICATION_OVERLAY`(2038) **之下**，
     * 所以理论上不会更高、反而更低。这里按用户要求实测一次，`addView` 失败或识别到
     * 层级没变化就降级回 2038（见 attach 的降级分支）。
     */
    private var preferredType: Int = WindowManager.LayoutParams.TYPE_SYSTEM_ALERT

    /**
     * 空岛态（用户 2026-10-25 的 P3 前置巧思）：
     * 没有宠物收在岛里时，岛必须**完全透明且不收触摸**，否则一块常驻的「·」既挡视线
     * 又白吃一次点击。只有宠物被拖到顶部上岛的那一刻才显形并激活触摸。
     */
    private var occupied = false

    /**
     * 当前形象包的名字（PET 槽显示用）。`null` = 还不知道/内置形象 ⇒ 用应用名兜底。
     *
     * **由宿主外部喂进来**（服务在挂载时给一次）：`IslandHost` 不读 `SkinStore`，
     * 保持"宿主只管画"的边界，也让 [IslandContent] 能在 JVM 单测里独立测。
     */
    private var skinName: String? = null

    // 【2026-11-20 已删除 `sayText` 字段与 `say()` 入口】
    //
    // 它们（连同 `machine.say(...)` 那一行）是 dsh185 为"岛内显示台词"加的适配层。
    // 用户 2026-11-20 拍板「**其实可以不显示台词的，岛内宠物不说话**」⇒ 服务侧不再调用，
    // dsh185 那处 `if (islandPetId == pet.id) island?.say(text, bubbleMs)` 已撤销。
    //
    // ⚠️ **将来若重新启用 SAY，必须把真机验证抓到的那一条带上**：
    // 超时淡出之后 `dimmed` 是 true，而它原本只有 `toggle()` / `dwell()` 会清 ——
    // 少了这一句，岛会「展开、显示台词、但整体只有 15% 不透明度」，用户看到的是
    // 一句几乎看不见的字（dsh185 就是这么翻的车）。**任何新的主动展示路径都是与 `dimmed` 竞争。**
    /** 正在跑的尺寸动画（**双向**：缩回与展开共用一套）。打断时取消。见 [render] 与 [IslandResize]。 */
    private var resizeAnim: ValueAnimator? = null
    private var capsule: LinearLayout? = null
    private var params: WindowManager.LayoutParams? = null
    private var label: TextView? = null
    private var lastSafeTop = Int.MIN_VALUE

    /**
     * 被热区挡掉的按下次数（手指落在中心 360px 之外）。
     *
     * 只给 dump 看：它递增说明"防误触真的在生效"，而不是又被谁悄悄关掉了。
     * 注意它**不代表触摸区被改**——窗口始终整窗可触，见 [onTouch] 那一段注释。
     */
    private var hotZoneBlocked = 0

    /**
     * 驻留超时后进入「隐身」态：保持展开尺寸但把整层压到极低不透明度（用户 2026-10-25）。
     *
     * 只有**经历过一次驻留**才会变淡——刚启动、用户还没点过的时候保持清晰可见，
     * 否则「一条几乎看不见的胶囊」会让人以为灵动岛没生效。
     */
    private var dimmed = false

    /**
     * **内容**不透明度（背景色 + 文字），与窗口不透明度彻底分开（2026-11-20 dsh187）。
     *
     * ## 为什么要拆成两个
     *
     * 用户真机反馈（真我 GT8）：「进入隐藏态之后就丢失了触摸」「测试机淡出到 0.15 后还能点到，
     * **真我 GT8 上就不行了**」。
     *
     * 原因不是代码写错，是**系统拿 `LayoutParams.alpha` 判"这个 overlay 够不够可见、要不要转
     * 发触摸"**：0.15 落在 GT2 的阈值之上、GT8 的阈值之下 ⇒ 同一份代码在 GT8 上直接穿透。
     * 项目更早有同源记录：`alpha = 0.02` 时窗口被判不可见、触摸直接穿透。
     *
     * ⇒ **窗口 alpha 在占用态恒为 1f**（永远是个"可见窗口"，触摸一定可达），
     * 「隐身」效果改由本字段 + [pill] 的颜色 alpha + `label.alpha` 表达。
     * 视觉上仍然几乎看不见，但系统认为它可见。
     *
     * ⚠️ **不要再把窗口 alpha 拿去表达淡出** —— 那是在用"系统可见性判定"当调色板。
     */
    private var visualAlpha = 1f

    /**
     * 驻留计时的驱动源。
     *
     * **不能挂在桌宠的帧循环上**：宠物暂停（或窗口还没起来）时那个循环就停了，
     * 结果「点了展开 → 宠物恰好暂停 → 胶囊永远卡在展开态」（dsh52 实测踩到）。
     * 灵动岛的时间线与宠物物理无关，所以自己排自己的。
     */
    private val handler = Handler(Looper.getMainLooper())

    /** 驻留结束（缩回）时的回调：宠物被收进岛后要靠它回到屏幕上。 */
    private var onRetracted: (() -> Unit)? = null

    private val tickRunnable = object : Runnable {
        override fun run() {
            advance()
            if (machine.phase == IslandMachine.Phase.DWELLING) {
                handler.postDelayed(this, TICK_MS)
            }
        }
    }

    /**
     * 推进计时并在**缩回那一刻**触发回调（把收进岛的宠物放回屏幕）。
     *
     * 两个驱动源（内部 Handler 和宿主帧循环的 [tick]）都走这里，否则谁先超时谁
     * 就把状态改了、回调却没人调——真机表现就是「岛缩回去了，宠物再也不出现」
     * （dsh56 实测踩到：帧循环抢在 Handler 前面把 tick 吃掉了）。
     */
    private fun advance() {
        val phaseBefore = machine.phase
        if (!machine.tick(SystemClock.uptimeMillis())) return
        // ★ 只有「进入了 RETRACTED」才压暗 / 沉底 —— 绝不能写成「相位变了」。
        //
        // 三槽位版的 `tick()` 返回 true 的含义比两态版宽：**SAY 到期时相位仍是 DWELLING**
        // （内容从播报换回宠物），但那同样是一次可见变化，必须重绘。
        // 沿用旧写法（tick 返回 true ⟹ 缩回了）的后果：播报一到期，岛就在还该显示宠物时
        // 被压到 DIM_ALPHA。（`followMode` 下再沉成细线那条分支已于 2026-11-20 删除。）
        // 判据见 IslandMachineTest 的 `say takes over a dwelling pet then falls back...`。
        val justRetracted = machine.phase == IslandMachine.Phase.RETRACTED &&
            phaseBefore != IslandMachine.Phase.RETRACTED
        if (justRetracted) {
            // 驻留超时 → 缩回 + 进入隐身（用户 2026-10-25：不要一直亮着挡屏幕）。
            //
            // 2026-11-20 用户确认：**驻留行为只剩"超时淡出"这一种**，原来的
            // 「跟随状态栏」（`followMode` + `sleep()` 沉成 2dp 热条）已整档删除。
            // 用户给的两条理由（原文见 `progress_shell.md` §40）：
            //   ① 它是「旧行为（点不到）+ 新行为（嵌入状态栏）」之间的临时产物，
            //      而且落点在状态栏**下方**，不符合它被设计出来的目的；
            //   ② 真需要监听状态栏的话，**在超时淡出里补**就行，用不着另一套机制。
            // ⇒ **不要因为"看起来还能用"把 `sleep()` 加回来**；要加先问用户。
            dimmed = true
        }
        // 顺序不能反：`render()` 要读 `dimmed` 决定 alpha，必须先设后画。
        render()
        // 回调只跑一次：宠物进出岛是配对动作，重复触发会让它反复闪。
        // **超时这里不放宠物**：用户 2026-10-25 报「过一段时间宠物会被强制弹出来」，
        // 根因就是这一行回调了 exitIsland。超时只变淡，放人只能靠用户点岛（toggle）。
    }

    val phase: IslandMachine.Phase get() = machine.phase

    /** 窗口是不是真的挂在屏上。服务用它判断解锁后要不要补挂。 */
    val isAttached: Boolean get() = capsule?.isAttachedToWindow == true

    /**
     * 把岛挂到窗口上。[safeTop] 是状态栏下方的可用区顶边。
     *
     * @return **窗口是否真的挂上了**。`addView` 会被系统拒绝（悬浮窗权限被撤回、
     *   无障碍刚被关掉导致 2032 令牌失效等），这时返回 `false` 且**不留下半成品**。
     *   调用方必须看返回值 —— 尤其是"换一个岛窗口"那条路径，它靠这个决定要不要拆旧的。
     *
     * 注意：`skip = true` 指"已经挂过了"（`capsule != null`），也算**成功**，
     * 因为结果同样是"屏幕上有一个岛"。
     */
    fun attach(safeTop: Int): Boolean {
        if (capsule != null) return true
        val density = context.resources.displayMetrics.density
        val view = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = pill(1f)
            setPadding((12 * density).toInt(), 0, (12 * density).toInt(), 0)
        }
        label = TextView(context).apply {
            setTextColor(Color.WHITE)
            textSize = 12f
            text = ""
            // ⚠️ 必须单行 + 省略号（2026-11-20 真机抓到的）：
            // 内容层接上真实台词后，长句（如「我游啊游，游过一百万个 token，一点都不喘！」）
            // 会在 102px 高的胶囊里**折成两行并被裁掉下半行** —— 截图可见。
            // 胶囊是"一行字"的形态，**不改窗口高度**（本批红线：宽高与 y 一行不动），
            // 所以由文字自己收尾：超出用省略号，任何长度都不会撑破胶囊。
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        view.addView(label, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ))
        // 不挂 OnClickListener —— 这是一个容易漏的 Android 细节：
        // clickable 的 View 即使 OnTouchListener 返回 false，也仍会落到 `View.onTouchEvent`
        // 里被吃掉，并在 ACTION_UP 时 `performClick()`；也就是说"热区外 return false"
        // 拦不住点击，toggle 照样执行。所以点击完全由下面的 touch listener 自己发起。
        view.isClickable = false
        // ★ 顶部中心热区防误触（P3 第 4 条 / C13）—— **只在 View 层判坐标，不碰系统触摸区**。
        //
        // 用户 2026-11-01 的顺序纠正很关键：第一版我用反射把窗口的可触摸区收缩到热区
        // （`TOUCHABLE_INSETS_CONTENT`），结果**整个岛点不动了**（「严重退化：现在灵动岛在屏幕上
        // 的时候完全点不了了！之前至少还能点」）。命令是「废弃底层收缩方案，改用手势坐标拦截」。
        //
        // 现在的语义：
        // ① **DOWN 落在中心热区外 → 直接 return false，一个事件都不消费**。
        //    窗口还是整窗可触（所以绝不会把岛自己点死），但"按压—抬起"不会被我们算成点击；
        // ② DOWN 在热区内 → 正常跟手势：位移超过 touch slop 认定是滑动（不 toggle），
        //    只有真正的 tap 才 performClick()。
        val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var moved = false
        var armed = false
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    // 热区外：立刻放手。返回 false 表示这份手势我们不接，后续 MOVE/UP 也不来烦我们。
                    armed = insideHotZone(event.rawX)
                    if (!armed) return@setOnTouchListener false
                    downX = event.rawX
                    downY = event.rawY
                    moved = false
                    true
                }

                android.view.MotionEvent.ACTION_MOVE -> {
                    if (kotlin.math.abs(event.rawX - downX) > slop ||
                        kotlin.math.abs(event.rawY - downY) > slop
                    ) {
                        moved = true
                    }
                    true
                }

                android.view.MotionEvent.ACTION_UP -> {
                    // 真正的"点一下"：只有落在热区里、且没滑动的抬起才算。
                    // performClick() 保留给无障碍（isClickable=false 时它只发 a11y 事件）。
                    if (armed && !moved) {
                        v.performClick()
                        toggle()
                    }
                    armed = false
                    true
                }

                android.view.MotionEvent.ACTION_CANCEL -> {
                    moved = false
                    armed = false
                    true
                }

                else -> false
            }
        }
        // 用户 2026-10-25 要求：允许在被遮挡时仍响应触摸。
        // 这是 tapjacking 防护的开关（API 31+），对我们这种"上方可能有系统窗口"的
        // 悬浮层是必须关掉的；低版本没有这个方法，直接跳过。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            view.setFilterTouchesWhenObscured(false)
        }
        preferredType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        val lp = WindowManager.LayoutParams(
            widthPx(IslandMachine.Phase.RETRACTED, density),
            heightPx(IslandMachine.Phase.RETRACTED, density),
            // 用户 2026-10-25：先试 TYPE_SYSTEM_ALERT(2003)，看能否压过系统状态栏。
            preferredType,
            // 可触摸（要能点），但不抢焦点、不被状态栏裁掉。
            // **必须带 FLAG_LAYOUT_NO_LIMITS**：只有 IN_SCREEN 时，系统的 `display` 坐标
            // 原点仍在状态栏下沿（真机 dumpsys 实测 `display=[0,96][1080,2412]`），
            // 于是请求 y=12 实际落在 96+12=**108**——用户 2026-10-25 两次反馈「岛依然偏低」
            // 就是这个。加了 NO_LIMITS 后 display 变成无限矩形，y 才是真正的屏幕坐标。
            // FLAG_NOT_TOUCH_MODAL：点击岛以外的地方照常交给下层（不吞整个屏幕的触摸）。
            // FLAG_NOT_TOUCHABLE：**初始就是空岛态**，没有宠物在岛里时不该吃任何点击。
            // setOccupied(true) 会把它去掉。
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            // 挖孔/刘海里也照常显示（否则顶部那条会被系统再压下去一次）。
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            y = topOffset(safeTop, density)
            lastSafeTop = safeTop
        }
        // addView 可能被系统拒绝（悬浮窗权限被撤回等）。这里必须检查返回值：
        // 写在 onFailure { return } 里的 return 只会从那个 lambda 返回，不会退出本函数。
        // 2003 在部分 ROM 上会抛 BadTokenException，失败就降级回 2038（用户要求的 try-catch 降级）。
        if (runCatching { windows.diagAddView(view, lp) }.isFailure) {
            if (lp.type == WindowManager.LayoutParams.TYPE_SYSTEM_ALERT) {
                preferredType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                lp.type = preferredType
                if (runCatching { windows.diagAddView(view, lp) }.isFailure) return false
            } else {
                return false
            }
        }
        capsule = view
        params = lp
        render()
        return true
    }

    /**
     * 按下点是否落在顶部中心热区里（屏幕绝对坐标）。
     *
     * **只在 View 层做逻辑判断，绝不碰系统触摸区**（用户 2026-11-01 的纠正，见 [IslandHotZone] 顶注）。
     * 窗口照常接收全部事件，热区外的那一下由 [onTouch] 直接 `return false` 不消费。
     */
    private fun insideHotZone(rawX: Float): Boolean {
        val metrics = context.resources.displayMetrics
        val ok = IslandHotZone.containsX(rawX, metrics.widthPixels, metrics.density)
        if (!ok) hotZoneBlocked++
        return ok
    }

    fun detach() {
        handler.removeCallbacks(tickRunnable)
        // 窗口马上要被 removeView，动画必须停 —— 否则它会继续对已下线的窗口调 updateViewLayout。
        cancelResize()
        // 下线前必须把收在岛里的宠物放出来，否则它会永久隐藏（沉浸模式/锁屏都会走到这）。
        val callback = onRetracted
        onRetracted = null
        callback?.invoke()
        val view = capsule ?: return
        capsule = null
        params = null
        label = null
        runCatching { windows.diagRemoveView(view) }
    }

    /** 横竖屏 / 安全区变化：只需要重算竖向偏移，宽度由 gravity 居中决定。 */
    fun relayout(safeTop: Int) {
        val lp = params ?: return
        if (safeTop == lastSafeTop) return
        lastSafeTop = safeTop
        lp.y = topOffset(safeTop, context.resources.displayMetrics.density)
        capsule?.let { runCatching { windows.updateViewLayout(it, lp) } }
    }

    /**
     * 岛的竖向位置。算术全在 [IslandGeometry.topOffset]（纯函数，有 JVM 单测）。
     *
     * 这里只剩"取哪一组输入"这一件事：`embedded` 早就在构造时定了，不该每次重算。
     *
     * ⚠️ **旧注释已作废**：原话是「实测状态栏那条区域内 overlay 收不到触摸，普通悬浮窗
     * 没有权限盖过它，所以完全嵌入 = 按钮点不动」。那个因果**是错的** ——
     * 真因是窗口令牌类型（`type=2038` 被状态栏压住并吃掉触摸），
     * 换成**无障碍服务的 `WindowManager`** 创建（令牌变 `type=2032`）就同时解决了
     * "盖不住"和"点不到"两件事，2026-11-20 三组对照 + 真机已验证。
     * 详见 [PetOverlayService.islandWindows]。
     */
    private fun topOffset(safeTop: Int, density: Float): Int =
        IslandGeometry.topOffset(safeTop, density, embeddedInStatusBar)

    /** 点一下：缩回 ↔ 驻留。 */
    /**
     * 切换空岛 / 占用态。
     *
     * 空岛：alpha=0 + `FLAG_NOT_TOUCHABLE`，屏幕上看不见、点击也穿透到桌面。
     * 占用：恢复胶囊外观、alpha=1、去掉 NOT_TOUCHABLE —— 这是唯一会接收触摸的时段。
     */
    fun setOccupied(value: Boolean) {
        if (occupied == value) return
        occupied = value
        val lp = params ?: return
        val view = capsule ?: return
        val density = context.resources.displayMetrics.density
        lp.flags = if (value) {
            lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        } else {
            lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        if (value) {
            applyVisualAlpha(targetVisualAlpha())
            render()
        } else {
            // 岛空掉是「立刻消失」，不做缩小动画：宠物刚被放出来，再让它看着岛慢慢缩
            // 会显得拖沓；而且此时 alpha 归 0，动画等于让用户看一段看不见的过程。
            cancelResize()
            clearLabel()
            lp.alpha = 0f
            // 内容不透明度也归零：不归零的话，下次入岛做"展开动画"会**从上次留下的 0.15 开始**，
            // 起点取决于上一次是淡出态还是正常态 —— 那种"同一个动作两次观感不同"最难查。
            visualAlpha = 0f
            lp.width = widthPx(IslandMachine.Phase.RETRACTED, density)
            lp.height = heightPx(IslandMachine.Phase.RETRACTED, density)
        }
        runCatching { windows.updateViewLayout(view, lp) }
    }

    /**
     * 岛当前是否"占用"（有宠物在岛上）。P4 阶段 D 的只读探针。
     *
     * 与 `setOccupied` 配对存在，但**不改变任何行为**——只是让 PetState 投影能读到它。
     */
    fun isOccupied(): Boolean = occupied
    private fun clearLabel() {
        label?.text = ""
        capsule?.background = null
    }

    // 【2026-11-20 已删除 `sleep()` / `wake()`，不要加回来】
    //
    // `sleep()` 是「跟随状态栏」那一档的实现：超时后把窗口沉成整屏宽 2dp 高的透明热条。
    // 用户 2026-11-20 拍板整档删除，理由两条（原文见 `progress_shell.md` §40）：
    //   ① 它是「旧行为（状态栏里点不到）+ 新行为（嵌入状态栏）」之间的临时产物，
    //      而且落点在状态栏**下方**，不符合它被设计出来的目的；
    //   ② 真需要监听状态栏，**在超时淡出里补**就行，用不着另一套机制。
    //
    // `wake()` 是它的配套：只因为 `sleep()` 破坏了 宽/高/透明度/触摸标志/`x`/`gravity`
    // 六项才需要「醒来时摆回去」。`sleep()` 删了之后这六项各有唯一主人：
    //   width/height/alpha/background/label -> render()
    //   flags                              -> attach() 初始 + setOccupied()
    //   y                                  -> attach() / relayout()
    //   x / gravity                        -> 只有 attach() 写过（恒为默认值）
    // 所以 `wake()` 恒等于 return，整段删；**字段归属表见 §39.1，别再造 wake() 2.0**。
    //
    // ⚠️ `render()` **不写** `y` / `flags` / `x` / `gravity`。将来若有新路径改这四项，
    // 正确的做法是**把它们纳入 `render()`**，而不是重新造一个「醒来恢复状态」的函数。

    /**
     * 告知当前形象名（PET 槽显示 `形象名 · 运行中`）。
     *
     * 只在**换了名字**时才重画：这个方法会被挂载路径调用，而重画会走 `render()`
     * （`render()` 写 width/height/alpha，只是目标值与当前相同，不会动动画）。
     */
    fun setSkinName(name: String?) {
        val next = name?.trim()?.takeIf { it.isNotEmpty() }
        if (next == skinName) return
        skinName = next
        if (occupied) render()
    }

    fun toggle() {
        // 任何交互都立刻恢复到 100% 不透明度（用户 2026-10-25 的隐身规则）。
        dimmed = false
        // ★ 三槽位版的 `tap()` 有两条**语义相反**的路径（2026-11-19 peer 审定）：
        //   缩回态 tap = 宠物入岛  → **不该**把宠物放出来（刚收进去就放出来，3 秒驻留白设）
        //   展开态 tap = 用户主动关闭 → **该**放它出来
        // 两态版无条件 `callback?.invoke()`，在三槽位语义下会把"刚收进岛"这一步立刻撤销。
        //
        // 注意 `onRetracted` 在缩回态这条路径上**保持原值不清空**：它的语义是
        // "宠物出岛时放回屏幕"，只有用户真的把它关掉（或岛下线）才该兑现。
        // 超时缩回不兑现（用户 2026-10-25 投诉过"宠物被强制弹出来"）。
        //
        // ⚠️ 承诺的两端只有两处：**这里**（用户主动关闭）与 [detach]（岛下线 / 锁屏 /
        // 沉浸模式 / 设置里关掉岛）。若哪天新增一条销毁路径，必须同样兑现 ——
        // 否则宠物会**永远留在岛上回不到屏幕**，用户看到的是"宠物被我点没了"。
        // 反过来说：展开、超时缩回、重新收进岛都**不许**动它，否则会提前把宠物弹回屏幕。
        val wasRetracted = machine.phase == IslandMachine.Phase.RETRACTED
        machine.tap(SystemClock.uptimeMillis())
        render()
        handler.removeCallbacks(tickRunnable)
        if (machine.phase == IslandMachine.Phase.DWELLING) {
            handler.postDelayed(tickRunnable, TICK_MS)
        }
        if (!wasRetracted) {
            val callback = onRetracted
            onRetracted = null
            callback?.invoke()
        }
    }

    /**
     * 外部请求展开（宠物被拖到顶部收进岛时用）：强制展开 + 驻留 [IslandMachine.DEFAULT_DWELL_MS]，
     * 缩回时回调 [after]。岛没挂上窗口时也照常计时，回调仍然会到。
     */
    fun dwell(after: (() -> Unit)? = null) {
        // 宠物刚进来：先显形，必须清晰可见。
        setOccupied(true)
        dimmed = false
        onRetracted = after
        machine.expand(SystemClock.uptimeMillis())
        render()
        handler.removeCallbacks(tickRunnable)
        handler.postDelayed(tickRunnable, TICK_MS)
    }

    /** 每帧推进（保留给宿主主动催一次；日常计时由内部 Handler 负责）。 */
    fun tick() {
        advance()
    }

    /** dump 里的文案不带空格（dump 按空格切字段，带空格会把字段读错）；空文案显示 `-`。 */
    private fun quote(s: String): String = if (s.isEmpty()) "-" else s.replace(" ", "_")

    fun debugSummary(): String {
        val p = params
        val typeName = when (p?.type) {
            WindowManager.LayoutParams.TYPE_SYSTEM_ALERT -> "SYS_ALERT"
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY -> "APP_OVERLAY"
            else -> "${p?.type}"
        }
        val metrics = context.resources.displayMetrics
        val hotW = IslandHotZone.widthPx(metrics.widthPixels, metrics.density)
        // `slot=` 与 `text=` 是内容层（2026-11-20）的可观测出口：**没有它们，"岛上显示的是哪一槽"
        // 就只能靠看屏幕**，而 adb 验收要的是 dump 字段（本项目一贯的"只做状态转移级验证"）。
        val slot = machine.activeSlot(SystemClock.uptimeMillis())
        // `va=` 是**内容**不透明度（背景/文字），与窗口 `alpha=` 分开报：
        // GT8 那条"隐藏态丢触摸"的验收就是看这两个值的关系 —— 正确状态是
        // `alpha=1.0`（窗口可见、触摸可达）+ `va=0.15`（几乎看不见）。
        // dsh339：`emb=` 报"这个窗口建在无障碍上下文里还是降级态"。
        // 原来只有 `type=`，可它恒为 `APP_OVERLAY`（建窗时两种上下文传的都是它），
        // 于是 dump 永远分不出嵌入/降级 —— GT8 那边验收时没法从日志判断到底走了哪条路。
        return "island=${machine.phase} slot=${slot ?: "NONE"} " +
            "emb=$embeddedInStatusBar " +
            "text=${quote(label?.text?.toString().orEmpty())} " +
            "size=${p?.width}x${p?.height} y=${p?.y} " +
            "alpha=${p?.alpha} va=$visualAlpha dim=$dimmed occupied=$occupied type=$typeName " +
            "attached=${capsule?.isAttachedToWindow == true} " +
            "hot=${hotW}px blocked=$hotZoneBlocked"
    }

    /**
     * 把当前 [IslandMachine.Phase] 与 `occupied`/`dimmed` 落成窗口参数。
     *
     * ## 尺寸变化要做动画，**两个方向都做**（用户 2026-11-20 两轮要求）
     *
     * 第一轮（缩回）：「灵动岛隐藏的时候他触摸面积同样会变小，这个在用户眼里看起来是
     * **瞬间消失了**，建议加个动画过度，起码不要让用户立即看到变小，而是看到变小的过程。」
     *
     * 第二轮（展开）：「在用户点击隐藏状态的区域来恢复灵动岛时，其实可以将灵动岛缩小成隐藏态的
     * 动画**倒放**，以此来实现用户点击隐藏态区域可以看到展开灵动岛的动画过度。」
     *
     * ⚠️ **旧注释写的"只有变小才动画、放大一步到位（防死区）"已被推翻**：那条理由属于
     * "窗口是超集、内容在里面动"的参考项目；我们的 `capsule` **撑满窗口**，
     * 放大动画期间窗口的每一像素都是看得见的胶囊，**没有死区**。详见 [IslandResize] 类头。
     *
     * ## ⚠️ 打断时"落终态"必须按**当前 phase** 重算，不能回到动画起点
     *
     * 动画跑到一半时，任何一条路径都可能再次调 `render()`：用户点了岛、宠物要入岛
     * （`enterIsland` → `dwell`）、旋转、insets 变化。这些情况下 `machine.phase` 已经是新值，
     * 本函数会**重新算目标尺寸**并直接落到**新目标**（两个方向都可能）。
     *
     * **绝不能"取消动画后回到动画开始前的值"**：那会让"点了一下，岛反而缩没了"。
     *
     * ## ⭐ 两条分支都必须把**内容不透明度**落到目标值（dsh187 的 bug 就在这）
     *
     * 用户原话：「在隐藏状态下展开灵动岛时，灵动岛会**以隐藏状态的窗口透明度来展开**，
     * 并不会恢复原来的颜色。」
     *
     * 真因：dsh187 把隐身从 `p.alpha` 挪到内容 alpha，但**跳变分支只落了 `width/height`**，
     * 漏了内容 alpha ⇒ 从淡出态点开时岛用 0.15 的颜色展开。
     *
     * ⇒ 现在 `endVisualAlpha` 只算一次（[IslandResize.visualAlphaFor]），
     * **跳变分支直接 apply、动画分支当插值终点** —— 让"漏一条分支"变得不可能。
     *
     * ## 窗口 alpha 的终点来自 [targetWindowAlpha]
     *
     * 占用态恒 1f（触摸可达性靠它），空岛 0f —— **不是写死的淡出常量**，
     * 也不是用来表达"隐身"的（那是内容 alpha 的事，见 [visualAlpha]）。
     */
    private fun render() {
        val density = context.resources.displayMetrics.density
        val p = params ?: return
        val view = capsule ?: return
        val phase = machine.phase
        val targetW = widthPx(phase, density)
        val targetH = heightPx(phase, density)
        // 窗口 alpha：占用态**恒为 1f**（触摸可达性靠它，见 [visualAlpha] 的说明）；
        // 空岛才归 0 —— 那时窗口同时带 `FLAG_NOT_TOUCHABLE`，本来就该穿透。
        val endWindowAlpha = targetWindowAlpha()
        val endVisualAlpha = targetVisualAlpha()

        // 背景/文字立刻按 phase 提交，不参与尺寸插值 —— 让文字跟着窗口一起缩放会更花，
        // 而且缩到 56dp 宽时文字本来就要换（RETRACTED_TEXT）。
        if (!occupied) {
            // 空岛：连「·」都不画，也不能有胶囊背景，否则会在屏幕上留一个小点。
            view.background = null
            label?.text = ""
            visualAlpha = 0f
        } else {
            // 尺寸动画在跑时**由动画帧驱动** `visualAlpha`，这里不要覆盖它
            // （否则每帧都被拉回目标值，淡出过程一帧就跳完了）。
            if (resizeAnim == null) visualAlpha = endVisualAlpha
            applyVisualAlpha(visualAlpha)
            // ★ 2026-11-20：内容层接线。**只看 `activeSlot`，不在这里再写一遍优先级 if 链**
            // （SAY > PET > CHARGE 的唯一真源在 IslandMachine.activeSlot，它的 KDoc 写明
            // 了改优先级要先看 IslandMachineTest 的 priority 那几条）。
            // 槽位 → 字符串这段纯映射在 IslandContent（零 Android 依赖，有 JVM 单测）。
            //
            // ⚠️ 内容切换**不会**触发尺寸动画：SAY 到期回落 PET 时 phase 仍是 DWELLING、宽高不变
            // ⇒ 下面 `shouldAnimate` 的 `targetW != p.width` 为 false。
            // `sayText` 传 `null`：岛上不显示台词（用户 2026-11-20 拍板）。
            // **仍然走 `activeSlot()` 而不是退回只读 `phase`** —— 那会把"优先级只有一处
            // 定义"这条约束自己拆掉，将来重开 SAY 时会得到两份互相漂移的优先级。
            label?.text = IslandContent.forSlot(
                slot = machine.activeSlot(SystemClock.uptimeMillis()),
                skinName = skinName,
                sayText = null,
            )
        }

        if (IslandResize.shouldAnimate(p.width, targetW, occupied)) {
            animateResize(
                fromW = p.width,
                fromH = p.height,
                fromVisualAlpha = visualAlpha,
                toW = targetW,
                toH = targetH,
                toVisualAlpha = endVisualAlpha,
            )
        } else {
            // 等宽 / 空岛 / 首帧：取消在跑的动画并直接落到目标值。
            //
            // ★ dsh189 修的就是这里：以前只落 width/height/alpha，**漏了内容不透明度** ⇒
            //   从淡出态（va=0.15）展开时，岛用 0.15 的颜色展开，用户看到的正是
            //   「以隐藏状态的窗口透明度来展开，并不会恢复原来的颜色」。
            //   现在 `endVisualAlpha` 是**同一个值、两条分支都用它**，漏不掉。
            cancelResize()
            p.width = targetW
            p.height = targetH
            p.alpha = endWindowAlpha
            applyVisualAlpha(endVisualAlpha)
            runCatching { windows.updateViewLayout(view, p) }
        }
    }

    /** 窗口不透明度：**占用态恒 1f**。它决定系统认不认这个 overlay 可触摸，不是调色板。 */
    private fun targetWindowAlpha(): Float = if (occupied) 1f else 0f

    /**
     * 内容不透明度：`dimmed` 那条就是「超时淡出」的唯一落点（背景色 + 文字）。
     *
     * **映射本身在 [IslandResize.visualAlphaFor]**，这里只是把状态喂进去 ——
     * dsh187 的教训：这个值如果有第二份算法，迟早有一条路径算出不一样的结果。
     */
    private fun targetVisualAlpha(): Float =
        IslandResize.visualAlphaFor(occupied = occupied, dimmed = dimmed, dimAlpha = DIM_ALPHA)

    /** 把内容不透明度落到视图上（背景色 alpha + 文字 alpha）。**不碰窗口 alpha。** */
    private fun applyVisualAlpha(alpha: Float) {
        val a = alpha.coerceIn(0f, 1f)
        visualAlpha = a
        val view = capsule ?: return
        view.background = pill(a)
        label?.alpha = a
    }

    /**
     * 尺寸动画（**双向**：缩回与展开共用一套）：逐帧改 `LayoutParams` 的宽/高 + 内容不透明度，
     * 每帧 `updateViewLayout`。
     *
     * 为什么逐帧改窗口而不是让 View 内部缩放：`capsule` 是撑满窗口的 `LinearLayout`，
     * **视觉尺寸恒等于窗口尺寸**，所以动画窗口就是动画视觉，而且**不产生"窗口大于可见内容"
     * 的死区环** —— 也正因为这条，"放大做动画会圈出死区"的旧担心不成立，两个方向都能做。
     *
     * ⚠️ **永远不要在这里改 `p.alpha`**：窗口 alpha 是系统判定"可不可触"的输入（GT8 上
     * 用到 0.15 就会在隐藏态丢触摸）。这里插的是 [visualAlpha]（背景色 + 文字）。
     */
    private fun animateResize(
        fromW: Int,
        fromH: Int,
        fromVisualAlpha: Float,
        toW: Int,
        toH: Int,
        toVisualAlpha: Float,
    ) {
        cancelResize()
        val p = params ?: return
        val view = capsule ?: return
        // 实测埋点（用户 2026-11-20 要求核"实际耗时与帧数"）：updateViewLayout 是跨进程调用，
        // ColorOS 上逐帧调用可能被节流 —— 如果实测帧数远低于预期，就不是调时长能解决的，
        // 得改成 View 层 scaleX/scaleY 动画 + 窗口尺寸最后一步落定（不跨进程）。
        val startedAt = SystemClock.uptimeMillis()
        var frames = 0
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = IslandResize.DURATION_MS
            // 匀速。**不要换回 Decelerate**：它在 t=0.5 时已走完约 75% 的距离，
            // 用户看到的就是"前一半时间几乎缩完了，后一半在慢慢挪" —— 那正是他说的"太快"。
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                val t = anim.animatedValue as Float
                p.width = IslandResize.lerp(fromW, toW, t)
                p.height = IslandResize.lerp(fromH, toH, t)
                // ⚠️ 插的是**内容**不透明度，不是 `p.alpha`：窗口 alpha 必须恒 1f，否则
                // GT8 会在动画途中就把窗口判成不可见、触摸整段丢失（见 [visualAlpha]）。
                applyVisualAlpha(IslandResize.lerpAlpha(fromVisualAlpha, toVisualAlpha, t))
                runCatching { windows.updateViewLayout(view, p) }
                frames++
            }
            addListener(object : AnimatorListenerAdapter() {
                // ⚠️ `cancel()` **也会**回调 `onAnimationEnd` —— 这是设备实测抓到的坑：
                //
                // 展开动画刚起头就被 `setOccupied(false)` 取消，结果日志写成
                // `resize done dir=shrink frames=1 elapsed=1ms 504px->168px` ——
                // **一条骗人的"完成"记录**（看着像动画跑完了，其实一帧都没画），
                // 而且取消时还会把**旧目标** `toVisualAlpha` 写回内容 alpha（覆盖新状态）。
                //
                // ⇒ 必须自己记 `cancelled`：取消时**不落值、只记实情**，落值交给下一步 render。
                var cancelled = false

                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    val dir = if (toW > fromW) "grow" else "shrink"
                    if (cancelled) {
                        // 只记录"停在哪"，不动任何参数 —— 新目标由发起取消的那条路径（render/setOccupied）去落。
                        Log.i(
                            TAG_RESIZE,
                            "resize cancelled dir=$dir frames=$frames " +
                                "elapsed=${SystemClock.uptimeMillis() - startedAt}ms " +
                                "at=${p.width}px (目标 ${toW}px) winAlpha=${p.alpha} visual=$visualAlpha",
                        )
                        return
                    }
                    // 正常收尾必须落到精确值：最后一帧的 t 可能不是 1。
                    applyVisualAlpha(toVisualAlpha)
                    // 一行一条，进出岛是低频事件；留着它下次调时长时还能直接量。
                    // 带上方向：展开和缩回共用这一条日志，没有方向就读不出是哪一次。
                    Log.i(
                        TAG_RESIZE,
                        "resize done dir=$dir frames=$frames " +
                            "elapsed=${SystemClock.uptimeMillis() - startedAt}ms " +
                            "target=${IslandResize.DURATION_MS}ms ${fromW}px->${toW}px " +
                            "winAlpha=${p.alpha} visual=$fromVisualAlpha->$toVisualAlpha",
                    )
                }
            })
        }
        resizeAnim = animator
        animator.start()
    }

    /** 取消在跑的尺寸动画并清空引用（幂等）。缩回/展开/入岛/卸载都可能调它。 */
    private fun cancelResize() {
        resizeAnim?.let { anim ->
            anim.removeAllUpdateListeners()
            anim.cancel()
        }
        resizeAnim = null
    }

    private fun widthPx(phase: IslandMachine.Phase, density: Float): Int =
        ((if (phase == IslandMachine.Phase.DWELLING) DWELLING_WIDTH_DP else RETRACTED_WIDTH_DP) * density)
            .toInt().coerceAtLeast(1)

    private fun heightPx(phase: IslandMachine.Phase, density: Float): Int =
        ((if (phase == IslandMachine.Phase.DWELLING) DWELLING_HEIGHT_DP else RETRACTED_HEIGHT_DP) * density)
            .toInt().coerceAtLeast(1)

    /**
     * 胶囊背景，`alpha` 是**内容不透明度**（0..1），不是窗口不透明度。
     *
     * ⚠️ 这两者必须分开（2026-11-20 dsh187，用户真机反馈推出）：
     * 系统的"这个 overlay 能不能收到触摸"看的是 **`WindowManager.LayoutParams.alpha`**，
     * 一旦它被压到 0.15，**某些 ROM（真我 GT8 实测）直接判窗口不可见 ⇒ 触摸穿透**。
     * ⇒ 窗口 alpha 永远 1f（占用态），"隐身"由这里的颜色 alpha 表达。
     */
    private fun pill(alpha: Float): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = 999f * context.resources.displayMetrics.density
        val a = alpha.coerceIn(0f, 1f)
        setColor(Color.argb((0xD9 * a).toInt(), 0x14, 0x14, 0x14))
        setStroke(
            (1 * context.resources.displayMetrics.density).toInt(),
            Color.argb((0x40 * a).toInt(), 0xFF, 0xFF, 0xFF),
        )
    }

    private companion object {
        /** 缩回动画的实测埋点标签（一条日志，低频）。 */
        const val TAG_RESIZE = "ISLAND-RESIZE"

        const val RETRACTED_WIDTH_DP = 56f
        const val RETRACTED_HEIGHT_DP = 24f

        /**
         * 岛与状态栏的重叠量（dp）。**唯一定义在 [IslandGeometry.ISLAND_EMBED_DP]**，这里只是转发
         * （`const val`，编译期常量，`when` 分支里可以直接用）。免得两处常量各自漂移。
         *
         * 它现在**只影响降级路径**（没开无障碍、令牌 2038、岛只能贴在状态栏下沿之外）；
         * 嵌入态（令牌 2032）直接把岛放进状态栏里，用的是 0 而不是这个值。
         *
         * ---
         * 【2026-11-20 逐句对账，原文保留作历史】
         *
         * 原文：「实测状态栏区域内 overlay 收不到触摸，所以要"可点"就不能完全嵌入。
         *      8dp ≈ 24px 的重叠，观感是「从状态栏下沿长出来」，且下方 48px 可点。」
         *
         * - 「**状态栏区域内 overlay 收不到触摸**」→ **对**，但只对**应用自身创建**的窗口成立
         *   （令牌 2038，触摸被 SystemUI 吃掉）；
         * - 「所以"可点"就不能完全嵌入」→ **错**。用**无障碍服务的 `WindowManager`** 创建，
         *   令牌变 `type=2032`、窗口排到 StatusBar 之上，**既盖得住也点得到**（2026-11-20 真机双向验证）。
         *
         * ⇒ 这个 8dp 不是"只能这样"，而是**没开无障碍时的降级形态**。原因与证据见
         *   [IslandGeometry] 与 [PetOverlayService.islandWindows]。
         */
        const val ISLAND_EMBED_DP = IslandGeometry.ISLAND_EMBED_DP
        const val DWELLING_WIDTH_DP = 168f
        const val DWELLING_HEIGHT_DP = 34f
        /** 隐身态的整层不透明度（用户说 10%~20%，取 15%）。 */
        const val DIM_ALPHA = 0.15f
        /** 驻留计时的检查间隔：够细，人眼看不出一格的迟滞。 */
        const val TICK_MS = 150L
        // 文案常量的真源在 IslandContent（纯对象、可 JVM 测），这里不再各存一份。
    }
}
