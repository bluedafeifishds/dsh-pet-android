package com.bigfish.dshpet

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「菜单叠加态 × ATTACHED」的**接线**契约（dsh109，真机 Bug 1/2/3）。
 *
 * 为什么用静态扫描而不是纯单测：这三条 bug 全在"服务侧怎么调引擎"这一层——
 * 引擎自己算得再对，只要 `showActions()` 忘了 hold、或者 `PetView` 放行了 DOWN，
 * 真机上就是复现原样。几何/物理由 [PetEngineTest] 钉，接线由这里钉。
 *
 * 真机事故原文（用户 2026-11-07）：
 * 「1. 菜单里喂食会掉落 2. 菜单时的点击会解吸 3. 菜单时宠物在奔跑」
 * 死命令：「进入 MENU 叠加态时，必须强制把 vx 和 vy 清零，并暂停一切 MOVE 相关的物理与动画」
 * 「在 MENU 打开、以及通过菜单触发 EAT 等动作的整个周期内，绝对不允许清除 ATTACHED 标记」
 */
class MenuStateWiringTest {

    private fun source(relative: String): String {
        val candidates = listOf(
            "src/main/java/com/bigfish/dshpet/$relative",
            "app/src/main/java/com/bigfish/dshpet/$relative",
        )
        val file = candidates.map { File(it) }.firstOrNull { it.isFile }
            ?: error("找不到 $relative（工作目录=${File(".").absolutePath}）")
        return file.readText()
    }

    /** 剥掉注释再扫：源码里的警告注释不该把测试逼红（与 TouchInsetsWiringTest 同一口径）。 */
    private fun code(text: String): String = text.lines()
        .map { it.substringBefore("//") }
        .filterNot { it.trimStart().startsWith("*") }
        .joinToString("\n")

    /** 截出某个函数的函数体：到下一个 `\n    private fun` / `\n    fun` / 文件尾。 */
    private fun body(text: String, signature: String): String {
        val start = text.indexOf(signature)
        assertTrue("源码里找不到 $signature", start >= 0)
        val rest = text.substring(start + signature.length)
        val end = listOf(rest.indexOf("\n    private fun "), rest.indexOf("\n    fun "), rest.indexOf("\n    override fun "))
            .filter { it > 0 }
            .minOrNull() ?: rest.length
        return rest.substring(0, end)
    }

    /**
     * dsh237（用户 2026-11-21 改口径）：菜单开着**不冻结**宠物，只把姿态换成
     * 「被鼠标拖拽悬空反馈」并**循环播**。
     *
     * 用户原话：「长按桌宠呼出菜单时，桌宠不冻结，而是播放"被鼠标拖拽悬空反馈"」，
     * 并给了否掉"留在原地"的理由：「这个要冻结（不播放）所有关于移动坐标的动画，
     * 会少点新鲜感」。⇒ 三条钉死：**没有整帧闸门**、**姿态用循环而不是定格**、**物理照常**。
     */
    @Test
    fun theMenuReplacesTheIdlePoseInsteadOfFreezingThePet() {
        val text = source("PetEngine.kt")
        assertFalse("menuHold 整帧闸门已退休，不许回来", text.contains("var menuHold"))
        assertFalse("advance 不许再有菜单冻结 return", text.contains("if (menuHold) return"))
        assertTrue("必须有菜单姿态覆盖通道", text.contains("var menuPose: ClipSpec?"))
        // 姿态覆盖必须在 idle() 里生效（这样"待机"就是悬空反馈，且随 idle 循环）。
        val idleFn = body(text, "private fun idle() {")
        assertTrue("idle() 必须优先用菜单姿态", idleFn.contains("menuPose ?: pick(\"idle\")"))
        // 姿态是**循环**，不是 hold 定格：setMenuPose 不许写 hold。
        val setPose = body(text, "fun setMenuPose(clip: ClipSpec?) {")
        assertFalse("姿态覆盖不许用 hold（那是定格，用户否掉的就是它）", setPose.contains("hold ="))
        assertTrue("重复设置同一段不许重开（否则会被钉在第 0 帧）", setPose.contains("previous?.id == clip?.id"))
        // dsh238：空中不掉的保护在 settle()，而且**只对离地状态生效**
        // （站在地板上长按菜单不该被冻，否则"跳一下"之类的动作会被吃掉）。
        val settle = body(text, "private fun settle(dt: Double) {")
        assertTrue("settle() 必须有悬空姿态的竖直冻结", settle.contains("menuPose != null") && settle.contains("airborne"))
        assertFalse("竖直冻结不许退化成整帧闸门", settle.contains("if (menuPose != null) return"))
    }

    @Test
    fun theServiceHoldsTheMenuPetAndReleasesItSafely() {
        val text = code(source("PetOverlayService.kt"))
        val show = body(text, "private fun showActions(petId: Int, startLevel: MenuLevel = MenuLevel.MAIN) {")
        assertTrue("showActions 必须开菜单会话", show.contains("enterMenuSession("))
        assertFalse("菜单期间不许再冻结物理/整帧", show.contains("holdForMenu"))
        assertTrue("菜单期间宠物窗口不接触摸", show.contains("menuOpen = true"))
        assertFalse("showActions 不许解吸", show.contains("edgePinned = false"))
        // dsh275：快捷操作卡片的按钮要直接弹形象列表（同一能力只有一种行为）。
        val picker = body(text, "private fun showSpawnPicker() {")
        assertTrue("卡片按钮必须直接开到 SKIN 层", picker.contains("showActions(0, MenuLevel.SKIN)"))

        val enter = body(text, "private fun enterMenuSession(petId: Int, surface: Surface) {")
        assertTrue("进会话先清动量", enter.contains("settleAtWall("))
        assertTrue("姿态换成 drag 组那段悬空反馈", enter.contains("setMenuPose(") && enter.contains("\"drag\""))
        assertTrue("C3：进入会话必须记下是哪一只打开的（菜单动作/台词落在它身上）",
            enter.contains("menuAnchorPetId = petId"))
        assertFalse("走远判据已删，服务侧不许再记位置映射（旧 menuAnchor[id] 字典）",
            enter.contains("menuAnchor["))

        // 解冻/收姿态的唯一实现是 exitMenuSession()（单一 owner）。
        val exit = body(text, "private fun exitMenuSession(reason: String) {")
        assertTrue("结束菜单会话必须收回姿态", exit.contains("setMenuPose(null)"))
        assertTrue("结束菜单会话必须把触摸放回来（无条件）", exit.contains("clearMenuTouchLock()"))
        assertFalse("结束菜单会话不许清 ATTACHED", exit.contains("edgePinned = false"))
        // 判据只看引擎自己的标志：集合被别的路径清过也要兜住（dsh235 的教训）。
        assertTrue("必须能兜住集合已空但姿态还盖着的情况", exit.contains("if (engine.menuPose == null) continue"))

        val unfreeze = body(text, "private fun unfreezeMenuPets(reason: String = \"menuClosed\") {")
        assertTrue("关菜单必须走到会话出口", unfreeze.contains("exitMenuSession("))

        // 锁屏/解锁也必须结束会话（否则姿态/触摸锁会跨过锁屏活下来）。
        val lock = body(text, "private fun freezeForLock(reason: String) {")
        assertTrue("锁屏必须结束菜单会话", lock.contains("exitMenuSession("))
        val resume = body(text, "private fun forceResumeAll(reason: String) {")
        assertTrue("解锁必须结束菜单会话", resume.contains("exitMenuSession("))
        assertFalse("unlock 路径不许再直接清集合", resume.contains("menuSession.clear()"))
    }

    /**
     * dsh237 审计：**每一次关闭都要留下可定位的审计**，判据不能挂在 `released > 0` 上
     * （2026-11-21 就是被这个门槛骗了一次，误判成"广播没到"）。
     *
     * 而且**一次关闭只打一行汇总**：锁屏一次会碰到 5 条路径（screenOff/invisible×2/
     * keyguard/watchdog），它们是信息，但分散成 5 行就看不出"这是一次事件"。
     * **不做按 reason 去重**（会丢掉"哪几条路真的走了"），要做的是**合并计数**。
     *
     * `menuWasOpen` 必须同时看两个独立证据（状态机 + 窗口），且**不许**再用死字段 `actionsPetId`。
     */
    @Test
    fun everyMenuCloseLeavesAnAuditableReason() {
        val text = code(source("PetOverlayService.kt"))
        val exit = body(text, "private fun exitMenuSession(reason: String) {")
        assertTrue("审计行必须是合并汇总", exit.contains("menu closed: paths=["))
        assertTrue("必须按 reason 计数（×N），不许去重", exit.contains("menuClosePaths[reason] = (menuClosePaths[reason] ?: 0) + 1"))
        // MenuHost 自关时回调在 detach 之后 ⇒ wasOpen 已经是 false；只看它会把最常走的路径静默掉。
        assertTrue("累积条件必须含 released>0（自关路径 wasOpen=false）", exit.contains("released > 0"))
        // 边界：自关 + 姿态已被别的路径收回（released==0）⇒ 还要第三条证据。
        assertTrue("必须用 open() 的返回值兜住 released==0 的自关", exit.contains("menuOpenedThisSession"))
        assertTrue("open() 的结果必须被记下来", source("PetOverlayService.kt").contains("menuOpenedThisSession = menu?.open("))
        assertTrue("只有窗口真的摘掉才打（锁屏期间只累积）", exit.contains("if (menu?.isAttached != true && menuClosePaths.isNotEmpty())"))
        val wasOpen = body(text, "private val menuWasOpen: Boolean")
        assertTrue("判据必须同时看状态机与窗口", wasOpen.contains("isOpen || it.isAttached"))
        assertFalse("不许再用死字段 actionsPetId 判菜单开没开", wasOpen.contains("actionsPetId"))

        val host = code(source("MenuHost.kt"))
        assertTrue("MenuHost 必须暴露 isAttached", host.contains("val isAttached: Boolean get() = card != null"))
        assertTrue("close 必须带 reason", host.contains("fun close(reason: String = \"service\")"))
        for (reason in listOf("outside", "back", "item", "interrupt")) {
            assertTrue("自关路径必须标注 reason=$reason", host.contains("close(\"$reason\")") || host.contains("onClosed(\"$reason\")"))
        }
        val destroy = body(text, "override fun onDestroy() {")
        assertTrue("销毁要入同一个漏斗", destroy.contains("closeMenu(\"destroy\")"))
        assertFalse("销毁不许绕过 closeMenu 直接关窗口", destroy.contains("menu?.close()"))
    }

    /**
     * dsh236（用户 2026-11-21 新报）：**解锁后菜单必须自动关掉**。
     *
     * 用户原话：「解锁手机时，桌宠受到重力掉下来了，但桌宠菜单还留在原地。」
     * 锁屏会解冻宠物 ⇒ 宠物立刻恢复重力和游走，而菜单钉在旧位置 ⇒ 必然分离。
     *
     * 纪律：关菜单必须走 [closeMenu]（内部 `exitMenuSession` 是唯一 owner），
     * **不许**在解锁分支里直接 `menu?.close()` —— 否则又回到"两个地方各关一半"。
     */
    @Test
    fun unlockingThePhoneClosesTheMenuThroughTheSingleOwner() {
        val text = code(source("PetOverlayService.kt"))
        val userPresent = text.substringAfter("intent.action == Intent.ACTION_USER_PRESENT")
            .substringBefore("} else if (intent.action == Intent.ACTION_SCREEN_OFF)")
        assertTrue("解锁必须关菜单", userPresent.contains("closeMenu(\"unlock\")"))
        assertFalse("解锁分支不许自己关窗口（必须走 closeMenu）", userPresent.contains("menu?.close()"))
        val close = body(text, "private fun closeMenu(reason: String = \"menuClosed\") {")
        assertTrue("关菜单必须交给会话出口", close.contains("unfreezeMenuPets(reason)"))
        // GT2 实测 USER_PRESENT 送不到 ⇒ 必须有兜底，否则这条修复在真机上等于没做。
        val lock = body(text, "private fun freezeForLock(reason: String) {")
        assertTrue("锁屏时必须记住'菜单是开着的'", lock.contains("menuOpenAcrossLock = true"))
        val fallback = body(text, "private fun closeMenuIfUnlockedAfterLock() {")
        assertTrue("兜底：看见锁屏解除就关菜单", fallback.contains("closeMenu(\"unlock\")"))
        assertTrue("兜底判据必须是 keyguard 状态", fallback.contains("keyguardLocked()"))
    }

    /**
     * dsh238：**「走远自动关」整条路已删**（用户 2026-11-21 拍板），这个用例从"验它工作"
     * 改成"验它不会再回来"。
     *
     * 为什么删（用户原话 + 实测）：
     * 1. 「删掉之后并不会有影响，因为呼出菜单后要是想移动桌宠，碰触（活动）到桌宠的同时
     *    菜单会自动关闭。」—— ⚠️ 实测路径是 `WATCH_OUTSIDE_TOUCH`（点到窗口外），
     *    **不是碰到宠物本身**（菜单开着时宠物窗口不接触摸）。
     * 2. 它和问题 3 互相排斥：实测这块屏幕上"从屏幕中部开菜单，最多走 412 引擎单位 < 阈值 479.6"
     *    ⇒ 永远不触发；
     * 3. 唯一活口（息屏再解锁）已被"解锁自动关菜单"接管。
     *
     * ⇒ 留一个"看起来在工作、实际永远不触发"的功能，是下一个人排查时的陷阱。
     */
    @Test
    fun theMenuNoLongerClosesByDistance() {
        val text = code(source("PetOverlayService.kt"))
        assertFalse("走远检查函数已删", text.contains("closeMenuIfPetWalkedAway"))
        assertFalse("阈值常量已删", text.contains("MENU_LEAVE_CLOSE_DP"))
        assertFalse("节流常量已删", text.contains("MENU_DISTANCE_CHECK_MS"))
        assertFalse("锚点字段已删（唯一用处就是走远判据）", text.contains("private val menuAnchor"))
        assertFalse("不许留下 reason=walkedAway 这种关闭原因", text.contains("closeMenu(\"walkedAway\")"))
        // 但"点外面能关"必须还在 —— 这是删掉距离兜底的前提。
        assertTrue("WATCH_OUTSIDE_TOUCH 必须保留（不自动关的前提）",
            code(source("MenuHost.kt")).contains("FLAG_WATCH_OUTSIDE_TOUCH"))
    }

    @Test
    fun theViewRefusesTouchesWhileTheMenuIsOpen() {
        val text = code(source("PetView.kt"))
        assertTrue("PetView 必须暴露菜单态", text.contains("var menuOpen: Boolean = false"))
        val down = body(text, "MotionEvent.ACTION_DOWN -> {")
        assertTrue("DOWN 必须判服务侧菜单态", down.contains("if (menuOpen)"))
        // dsh110（真机「关菜单后植物人」）：拦截条件里**不许**再串本手势的临时标记 ——
        // menuOpened 只在 DOWN 之后被清，串进来就等于每次 LONG_PRESS 之后永久吃掉所有触摸。
        val guardLine = down.lines().firstOrNull { it.contains("if (menuOpen") } ?: ""
        assertFalse("拦截条件不许包含 menuOpened（输入死锁的根因）", guardLine.contains("menuOpened"))
        assertTrue("菜单态要消费掉事件，不能漏给下层桌面", down.contains("return true"))

        val finish = body(text, "private fun finishGesture() {")
        assertTrue("手势结束必须复位 menuOpened", finish.contains("menuOpened = false"))
    }

    @Test
    fun everyMenuClosePathUnlocksTouch() {
        val text = code(source("PetOverlayService.kt"))
        assertTrue("必须有统一的触摸锁释放口", text.contains("private fun clearMenuTouchLock()"))
        val unfreeze = body(text, "private fun unfreezeMenuPets(reason: String = \"menuClosed\") {")
        assertTrue("关菜单（遮罩/返回键/内部项）必须放开触摸锁", unfreeze.contains("exitMenuSession("))
        val close = body(text, "private fun closeMenu(reason: String = \"menuClosed\") {")
        assertTrue("服务主动关菜单也必须放开触摸锁", close.contains("clearMenuTouchLock()"))
        assertTrue(
            "每帧自愈：菜单已关却还挂着触摸锁要无条件清掉",
            text.contains("if (menu?.isOpen != true && menuSession.isEmpty()) clearMenuTouchLock()"),
        )
    }

    @Test
    fun theWatchdogCanBreakAnyFreeze() {
        val text = code(source("modules/FeedingModule.kt"))
        assertTrue("看门狗必须有最高优先级复位", text.contains("engine.forceIdle()"))
        val engine = code(source("PetEngine.kt"))
        val force = body(engine, "fun forceIdle() {")
        assertTrue("看门狗必须清掉菜单姿态覆盖", force.contains("menuPose = null"))
        assertTrue("贴墙态复位后仍要挂起", force.contains("suspendPhysics()"))
    }

    @Test
    fun onlyAnActualDragMayBreakTheWallPin() {
        val text = code(source("PetEngine.kt"))
        val begin = body(text, "fun beginDrag() {")
        assertFalse("手指按下不许清 ATTACHED（真机 Bug 1/2 的根因）", begin.contains("edgePinned = false"))
        val pose = body(text, "fun startDragPose() {")
        assertTrue("确认拖拽时才解吸", pose.contains("edgePinned = false"))
        val click = body(text, "fun click() {")
        assertFalse("点击不许解吸", click.contains("edgePinned = false"))
    }
}