package com.bigfish.dshpet

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 200「前台应用感知」的**接线钉子**（纯源码扫描，JVM 单测）。
 *
 * ## 为什么这一批只能扫源码
 *
 * 真实行为要三样本机单测里没有的东西：可触摸的 `TYPE_APPLICATION_OVERLAY` 窗口、
 * 系统的无障碍事件投递、以及"用户真的切到另一个应用"。`testImplementation` 只有 junit
 * （没有 Robolectric，没有 Compose 运行时）。所以行为归真机验收单，这里钉**形状**。
 *
 * 本批最容易犯的六类形状错误，逐条对上：
 *
 * 1. **两条信号合并成一个判断** ⇒ GT8 上系统关无障碍时会连 196 一起失效；
 * 2. **在无障碍回调里干重活**（查 PackageManager / 读设置 / 直接改窗口）⇒ 热路径上做 IPC；
 * 3. **事件回调里直接 `setSurfaceHidden`** ⇒ 绕过唯一计算点，与幂等短路打架；
 * 4. **`updateVisibility()` 借过来当隐藏手段**（锁屏语义）；
 * 5. **申请 `QUERY_ALL_PACKAGES`**（Play 敏感 + 吓退用户）；
 * 6. **无障碍没开就把开关置灰**（用户会以为功能坏了）。
 */
class WatchAppsWiringTest {

    private fun moduleRoot(): File = listOf(File("src"), File("app/src"), File("android/app/src"))
        .map { it.absoluteFile }
        .firstOrNull { it.isDirectory }
        ?: error("找不到源码根目录，当前目录=${File(".").absolutePath}")

    private fun source(relative: String): String {
        val file = File(moduleRoot(), relative)
        assertTrue("源文件不存在：${file.path}", file.isFile)
        return file.readText(Charsets.UTF_8)
    }

    /** 去掉整行注释，避免注释里的词被当成代码（本项目的老坑）。 */
    private fun code(text: String): String = text.lines()
        .filterNot { it.trimStart().startsWith("//") }
        .filterNot { it.trimStart().startsWith("*") }
        .joinToString("\n")

    /**
     * 去掉 XML 注释。
     *
     * 为什么必须去：这些文件的注释**故意**会写出危险词作为反例
     * （Manifest 里「为什么走 `<queries>` 而不是 `QUERY_ALL_PACKAGES`」、
     * 无障碍配置里「不要再加 canTakeScreenshot」）。把注释算进断言就等于
     * "谁写得好谁挂"，第一条断言就把正确注释判成违规。
     */
    private fun xmlCode(text: String): String =
        text.replace(Regex("(?s)<!--.*?-->"), "")

    private val service = "main/java/com/bigfish/dshpet/PetOverlayService.kt"
    private val a11y = "main/java/com/bigfish/dshpet/IslandA11yService.kt"
    private val prefs = "main/java/com/bigfish/dshpet/PetPreferences.kt"
    private val advancedTab = "main/java/com/bigfish/dshpet/ui/tab/AdvancedTab.kt"

    // ── ① 路由与入口 ───────────────────────────────────────────────────────────

    @Test
    fun thePageIsRoutedAndReachable() {
        val page = code(source("main/java/com/bigfish/dshpet/ui/Page.kt"))
        assertTrue("必须声明 WATCH_APPS 页",
            page.contains("WATCH_APPS(R.string.page_watch_apps, R.string.entry_watch_apps_desc"))
        // isWired：新增页面必须真的是"能点到的"，否则就是零入口欠账。
        assertTrue("WATCH_APPS 必须标成 isWired = true", page.contains("Page.WATCH_APPS -> true"))

        val tabs = code(source("main/java/com/bigfish/dshpet/ui/nav/Tabs.kt"))
        assertTrue("必须归高级 Tab", tabs.contains("Page.WATCH_APPS -> Tab.ADVANCED"))

        val tab = code(source(advancedTab))
        assertTrue("高级 Tab 必须分派到这个页面",
            tab.contains("Page.WATCH_APPS -> WatchedAppsScreen("))
        // 自画顶栏的页面不许套 SubScreen（双顶栏 + 嵌套滚动，dsh196 闪退形状）。
        assertFalse("不许套 SubScreen", tab.contains("Page.WATCH_APPS -> SubScreen("))
        assertTrue("必须能返回", tab.contains("back = back"))
    }

    @Test
    fun theSwitchSitsNextToTheInAppHideSwitch() {
        val tab = code(source(advancedTab))
        val hide = tab.indexOf("R.string.advanced_hide_in_app")
        val watch = tab.indexOf("R.string.advanced_watch_apps")
        assertTrue("两个开关都必须存在", hide >= 0 && watch >= 0)
        assertTrue("前台应用感知紧挨着应用内隐藏（用户归为同一件事）", watch > hide)
        assertTrue("开关必须真的落到设置上",
            tab.contains("deps.options.copy(watchApps = on)"))
        // 200 的硬要求：无障碍没开时**不许置灰**。
        // 切片用**下一张卡的注释**当边界（`// ③ 权限`），不用定长字符数 —— 定长会随注释增删失效。
        val block = tab.substring(watch).substringBefore("// ③ 权限")
        assertFalse("开关不许置灰（置灰会被当成功能坏了）",
            block.contains("enabled = a11yState") || block.contains("enabled = false"))
        // 没绑上时给整行可点的引导（说明 + 点一下去系统设置），不做灰按钮。
        assertTrue("必须给无障碍引导行", block.contains("R.string.advanced_watch_apps_need_a11y"))
        assertTrue("引导行必须整行可点、跳系统设置",
            block.contains("openAccessibilitySettings("))
    }

    @Test
    fun theWatcherSetRoundTripsThroughPreferences() {
        val text = code(source(prefs))
        assertTrue("两个键名必须存在", text.contains("KEY_WATCH_APPS") && text.contains("KEY_WATCHED_APPS"))
        assertTrue("集合必须编码成单个 String 键", text.contains("WatchedAppsCodec.encode("))
        assertTrue("读的时候必须解码（坏值降级成空集）", text.contains("WatchedAppsCodec.decode("))
        // 两个键都必须登记进 WATCHED_KEYS（契约；即时生效靠 StateFlow，但契约不能漏）。
        val watched = text.substringAfter("val WATCHED_KEYS").substringBefore(")")
        assertTrue("KEY_WATCH_APPS 必须在 WATCHED_KEYS 里", watched.contains("KEY_WATCH_APPS"))
        assertTrue("KEY_WATCHED_APPS 必须在 WATCHED_KEYS 里", watched.contains("KEY_WATCHED_APPS"))
    }

    // ── ② 两条信号分开、一个合成点 ─────────────────────────────────────────────

    @Test
    fun theTwoSignalsStayIndependentAndMergeInOnePlace() {
        val text = code(source(service))
        // 200 的命令必须在 catalog 闸门之前（它不碰 catalog；服务没跑时不该打噪音日志）。
        val gate = text.indexOf("if (!catalogReady() && action != START")
        val handled = text.indexOf("if (action == WATCHED_FOREGROUND)")
        assertTrue("必须有 WATCHED_FOREGROUND 分支", handled >= 0)
        assertTrue("必须在 catalogReady() 闸门之前处理", handled in 0 until gate)
        assertTrue("服务没跑时必须只收掉这一次 start", text.substring(handled, gate)
            .contains("stopSelf(startId)"))
        // 两条命令各自独立：196 那条不许被改写成 200 的。
        assertTrue("196 的命令必须仍在", text.contains("if (action == APP_FOREGROUND)"))
        assertTrue("两条命令是不同的 action 名",
            text.contains("const val WATCHED_FOREGROUND") && text.contains("const val APP_FOREGROUND"))
        // ⚠️ 唯一合成点：`inAppHidden = ` 允许三种出现 —— 声明、赋值、以及作为
        // `verdict(inAppHidden = …)` 的具名实参。**赋值语句只许一处**（多一处就是第二个真相）。
        val fieldAssignments = text.lines()
            .map { it.trim() }
            .filter { it.startsWith("inAppHidden = ") }
            .filterNot { it.endsWith(",") }   // 具名实参以逗号结尾
            .filterNot { it.startsWith("private var") }
        assertEquals("inAppHidden 的赋值语句必须只有一处（多一处就是第二个真相）：$fieldAssignments",
            1, fieldAssignments.size)
        assertTrue("赋值的那一处必须写在 applyInAppHidden 里",
            fieldAssignments.first() == "inAppHidden = hide")
    }

    @Test
    fun theA11yCallbackOnlyFeedsTheDecisionAndNeverTouchesWindows() {
        val text = code(source(a11y))
        val callback = text.substringAfter("override fun onAccessibilityEvent(")
            .substringBefore("override fun onInterrupt(")
        val consume = text.substringAfter("private fun consumeForWatchApps(")
            .substringBefore("override fun onServiceConnected(")

        // 正：只认窗口状态变化，判定交给纯函数。
        assertTrue("必须只消费 TYPE_WINDOW_STATE_CHANGED",
            consume.contains("TYPE_WINDOW_STATE_CHANGED"))
        assertTrue("判定必须交给 WatchDecision（纯函数、有单测）",
            consume.contains("WatchDecision.decide("))
        assertTrue("命中集合必须来自进程内快照（热路径不许读设置）",
            consume.contains("PetRuntime.watchedApps.get()"))
        // 反：回调与判定都不许碰窗口 / 不许查系统 / 不许读设置。
        for (body in listOf(callback, consume)) {
            assertFalse("不许在事件回调里改窗口", body.contains("setSurfaceHidden"))
            assertFalse("不许在事件回调里调合成点", body.contains("applyInAppHidden"))
            assertFalse("不许在事件回调里查 PackageManager", body.contains("queryIntentActivities"))
            assertFalse("不许在事件回调里查已装应用", body.contains("getInstalledApplications"))
            assertFalse("不许在事件回调里读设置（一次解析就是一次磁盘+解析）",
                body.contains("preferences.options()"))
            assertFalse("不许借锁屏闸门", body.contains("updateVisibility("))
        }
    }

    /**
     * 200 第二版（quick-raven 退回的那条）：**迟滞是一个时间闸门，就必须有定时器**。
     *
     * 第一版只有事件路径，于是"闪进被监视应用 → 250ms 内回桌面 → 再来一个事件也不会有"
     * ⇒ 宠物永久卡在隐藏态。这里钉四件事：只有**一个**复核 Runnable、排之前先撤、
     * 事件路径与定时器路径共用同一个出口、定时器路径也不许碰窗口。
     */
    @Test
    fun theHysteresisHasOneTimerAndRechecksWithoutNewEvents() {
        val text = code(source(a11y))
        // 只有一个 Handler + 一个 Runnable：多排几个定时器就等于"最后一个到点才生效"。
        assertEquals("复核 Runnable 只许有一个", 1,
            Regex("private val recheck\\w* = Runnable").findAll(text).count())
        assertTrue("必须有主线程 Handler", text.contains("Handler(Looper.getMainLooper())"))
        assertTrue("必须有到点复核的实现", text.contains("private fun onNeutralRecheck()"))
        assertTrue("必须有纯函数复核入口（没事件也要能走完）",
            text.contains("WatchDecision.recheck("))
        assertTrue("中性起点必须由判定结果回写", text.contains("neutralSinceMs = outcome.neutralSinceMs"))

        // 排之前必须先撤（否则每次事件叠一个定时器）。
        val post = text.indexOf("handler.postDelayed(recheckRunnable")
        assertTrue("必须有 postDelayed", post > 0)
        val before = text.substring((post - 600).coerceAtLeast(0), post)
        assertTrue("排之前必须先 removeCallbacks", before.contains("handler.removeCallbacks(recheckRunnable"))

        // 两条路径共用一个出口（第一版正是缺了定时器那条）。
        assertTrue("事件路径必须调 applyOutcome", text.contains("applyOutcome(outcome, now)"))
        assertEquals("applyOutcome 必须是唯一落地处", 2,
            Regex("applyOutcome\\(outcome, now\\)").findAll(text).count())

        // 定时器路径同样不许碰窗口/读设置。
        val recheck = text.substringAfter("private fun onNeutralRecheck(")
            .substringBefore("override fun onInterrupt(")
        assertFalse("定时器路径不许改窗口", recheck.contains("setSurfaceHidden"))
        assertFalse("定时器路径不许调合成点", recheck.contains("applyInAppHidden"))
        assertFalse("定时器路径不许查 PackageManager", recheck.contains("queryIntentActivities"))

        // 解绑/销毁必须把定时器撤掉，否则服务没了还会跑一次并改状态。
        val clear = text.substringAfter("private fun clearWatchedForeground(")
            .substringBefore("override fun onInterrupt(")
        assertTrue("解绑时必须撤定时器", clear.contains("handler.removeCallbacks(recheckRunnable"))
        assertTrue("解绑时必须清中性起点", clear.contains("neutralSinceMs = null"))
    }

    @Test
    fun losingAccessibilityReleasesThePet() {
        val text = code(source(a11y))
        for (hook in listOf("override fun onUnbind(", "override fun onDestroy(")) {
            val body = text.substringAfter(hook).substringBefore("\n    override fun ")
            assertTrue("$hook 必须清零第三方前台状态", body.contains("clearWatchedForeground("))
        }
        // 兜底：系统杀服务时那两个回调不一定来（GT8 实测），所以服务侧还要有一条自愈。
        val serviceText = code(source(service))
        assertTrue("服务必须有无障碍消失的兜底", serviceText.contains("healWatchedIfA11yGone"))
        val tick = serviceText.substringAfter("if (++barCheckFrames >= 30)")
            .substringBefore("if (!started || userPaused")
        assertTrue("兜底必须挂在 0.5 秒节流里（不是每帧）",
            tick.contains("healWatchedIfA11yGone()"))
    }

    @Test
    fun theSnapshotAndTheStateBothFollowTheSwitch() {
        val text = code(source(service))
        val sync = text.substringAfter("private fun syncWatchedApps(")
            .substringBefore("private fun ")
        assertTrue("开关关掉必须清空监视集合",
            sync.contains("if (settings.watchApps) settings.watchedApps else emptySet()"))
        assertTrue("集合空了必须同时清掉状态（否则宠物一直藏着）",
            sync.contains("PetRuntime.watchedForeground.set(false)"))
        // 设置变化与启动瞬间都要灌一次（与 196 同一个出口）。
        assertTrue("reloadOptions 必须同步", text.contains("syncWatchedApps()"))
        val startPet = text.substringAfter("welcomePending = settings.welcomeEnabled")
            .substringBefore("} catch (e: Exception)")
        assertTrue("startPet 必须先灌一次再合成", startPet.contains("syncWatchedApps()"))
    }

    // ── ③ 权限与可见性 ─────────────────────────────────────────────────────────

    @Test
    fun packageVisibilityUsesTheNarrowLauncherIntentOnly() {
        val manifest = xmlCode(source("main/AndroidManifest.xml"))
        assertTrue("必须有 <queries>", manifest.contains("<queries>"))
        assertTrue("只放 MAIN", manifest.contains("android.intent.action.MAIN"))
        assertTrue("只放 LAUNCHER", manifest.contains("android.intent.category.LAUNCHER"))
        assertFalse("绝不许申请 QUERY_ALL_PACKAGES（Play 敏感 + 吓退用户）",
            manifest.contains("QUERY_ALL_PACKAGES"))
    }

    @Test
    fun theAccessibilityConfigStillAsksForTheMinimum() {
        val raw = source("main/res/xml/island_a11y_config.xml")
        val xml = xmlCode(raw)
        assertTrue("不读屏幕内容", xml.contains("canRetrieveWindowContent=\"false\""))
        assertTrue("只留窗口状态变化", xml.contains("typeWindowStateChanged"))
        assertFalse("不许开截图", xml.contains("canTakeScreenshot"))
        assertFalse("不许开手势", xml.contains("canPerformGestures"))
        // 200：那段「onAccessibilityEvent 是空实现」的双 stale 注释必须改掉。
        // ⚠️ 判据必须钉**整句**：`"不再是空实现"` 里也含 `"是空实现"` 五个字，只查那五个字
        // 会把正确的新注释判成违规（第二版断言就栽在这上面 —— 记下来，别改回去）。
        assertFalse("旧注释那句『代码里 onAccessibilityEvent 是空实现』必须删（改了实现不改注释＝骗下一个人）",
            raw.contains("代码里 onAccessibilityEvent 是空实现"))
        assertTrue("必须写明现在会消费事件", raw.contains("不再是空实现"))
        assertTrue("必须写清新的消费边界", raw.contains("取包名"))
        // KDoc 侧同理。⚠️ 同样必须钉整句：新 KDoc 里**引用**了旧说法
        // （「之前的『别在这里加逻辑』那条边界没有作废」），只查那六个字会误判
        // —— 这是本轮第二次栽在"散文里的子串"上（第三版断言）。
        val service0 = source(a11y)
        assertFalse("IslandA11yService KDoc 里那条禁令（『别在这里加逻辑：这个类的职责边界…』）必须改写",
            service0.contains("别在这里加逻辑：这个类的职责边界"))
    }

    @Test
    fun theCopyExistsInBothLocales() {
        val root = moduleRoot()
        val required = listOf(
            "page_watch_apps", "entry_watch_apps_desc", "advanced_watch_apps",
            "advanced_watch_apps_hint", "advanced_watch_apps_off_hint",
            "advanced_watch_apps_pick", "advanced_watch_apps_picked",
            "advanced_watch_apps_need_a11y", "watch_apps_search_hint", "watch_apps_count",
            "watch_apps_empty", "watch_apps_no_match", "watch_apps_limit_reached",
            "watch_apps_uninstalled", "watch_apps_add_by_pkg", "watch_apps_add_hint",
            "watch_apps_add_invalid", "watch_apps_add_unknown", "watch_apps_remove_uninstalled",
        )
        for (dir in listOf("values", "values-en")) {
            val file = File(root, "main/res/$dir/strings_advanced.xml")
            assertTrue("缺文案文件：$file", file.isFile)
            val keys = Regex("<string name=\"([^\"]+)\"")
                .findAll(file.readText(Charsets.UTF_8)).map { it.groupValues[1] }.toSet()
            for (key in required) {
                assertTrue("$dir 缺键 $key", keys.contains(key))
            }
        }
    }
}
