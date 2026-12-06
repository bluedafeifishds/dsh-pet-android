package com.bigfish.dshpet.modules

import com.bigfish.dshpet.ClipSpec
import com.bigfish.dshpet.PetHandle
import com.bigfish.dshpet.PetMode
import com.bigfish.dshpet.PetOptions
import com.bigfish.dshpet.RiceSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * 喂食模块（需求 5）：走向白饭 → 吃到碗空 → 生气 → 还有饭就再走过去，
 * 以及「拖动打断进食」这条硬要求。宿主是 [FakeHost]，没有 Android 也能跑。
 */
class FeedingModuleTest {

    private val host = FakeHost(PetOptions(feeding = true))
    private val module = FeedingModule().also { it.enable(host) }
    private val pet = FakeHost.pet(0)

    private fun frames(count: Int, seconds: Double = .05) {
        repeat(count) { module.onFrame(pet, seconds) }
    }

    /**
     * 把一只宠物的**世界**摆成 800×600（和本体同一块屏幕）。
     * 服务就是这么算的：`right = safe/scale - body`，分身按自己的比例除回去，
     * 所以两只宠物在世界里的地板线是同一条。
     */
    private fun place(target: PetHandle, safeWidth: Double = 800.0, safeHeight: Double = 600.0) {
        val ratio = host.scaleRatio(target)
        target.engine.resize(safeWidth / ratio - 216.0, safeHeight / ratio - 270.0)
        // 这几条用例要的是「站定之后被判定」，所以关掉自主游走：
        // 测试片只有 4 帧，开着 wander 它会一直在 MOVE，模块的闸门就会一直挡着。
        target.engine.wander = false
    }

    /** 让它掉到地板线上（世界坐标的地板线 = 600）。 */
    private fun fall(target: PetHandle) {
        repeat(80) { target.engine.advance(.05) }
    }

    @Test
    fun `menu offers a bowl, and a way to clear it`() {
        assertEquals(1, module.menuItems(pet).size)
        host.spawnRice()
        assertEquals(2, module.menuItems(pet).size)

        repeat(3) { host.spawnRice() }
        // 桌上四碗就满了：不再提供「再来一碗」，但收走还在。
        assertEquals(4, host.riceCount())
        assertEquals(1, module.menuItems(pet).size)
    }

    @Test
    fun `eats a bowl that is within reach, then goes back to idle`() {
        host.spawnRice()
        module.onFrame(pet, .05)
        assertEquals("走进食状态", "rice=1 feeding=eating", module.diagnostics())
        assertEquals("进食要播角色包里真正的「吃白饭」", "eat", pet.engine.clip.group)
        assertTrue("进食期间要按住那段动画", pet.engine.isHolding)
        assertTrue("占位的「好吃！」气泡该退场了", host.phrases.isEmpty())
        // 进入进食状态是这一帧的事，咬第一口发生在下一帧。
        module.onFrame(pet, .05)
        assertTrue("米堆要被一点点吃掉", host.bites.isNotEmpty())

        // 吃到时间耗尽：碗收走、直接回待机。
        // 用户 2026-10-24 回炉（问题 3）：「正常吃完不能生气」，生气只留给被强行拖拽打断。
        frames(60)
        assertEquals(0, host.riceCount())
        assertEquals("正常吃完就该回待机", "rice=0 feeding=idle", module.diagnostics())
        assertFalse("正常吃完不许生气", pet.engine.isAngry)

        repeat(100) { pet.engine.advance(.05) }
        assertFalse("按住的时间到了要松手，不能一直僵着", pet.engine.isHolding)
    }

    /**
     * 用户 2026-10-24 回炉（问题 3）：**只有**「用户强行拖拽打断吃食动画」才允许生气。
     * 并且不能在手指还按着的时候就切姿势——那样拖动会被生气姿势打断。
     */
    @Test
    fun `dragging the pet mid-meal makes it sulk once released`() {
        host.spawnRice()
        module.onFrame(pet, .05)
        frames(3)
        pet.engine.beginDrag()
        module.onFrame(pet, .05)
        assertEquals("拖动能打断进食", "rice=1 feeding=idle", module.diagnostics())
        assertFalse("手指还按着，先不切生气姿势（否则拖动被吃掉）", pet.engine.isAngry)

        pet.engine.cancelDrag()
        module.onFrame(pet, .05)
        assertTrue("松手之后才气鼓鼓", pet.engine.isAngry)
        assertEquals("rice=1 feeding=angry", module.diagnostics())
    }

    /** 拖走的是**碗**，不是吃食动画被打断——这种情况下不生气。 */
    @Test
    fun `dragging the bowl away never makes it sulk`() {
        host.spawnRice()
        module.onFrame(pet, .05)
        host.bowl[0] = host.bowl.first().copy(dragging = true)
        module.onFrame(pet, .05)
        assertEquals("rice=1 feeding=idle", module.diagnostics())
        assertFalse("端走饭碗不该招来怒气", pet.engine.isAngry)
    }

    @Test
    fun `dragging the pet interrupts the meal`() {
        host.spawnRice()
        module.onFrame(pet, .05)
        frames(3)
        val bitesWhenCaught = host.bites.size
        assertTrue(bitesWhenCaught > 0)

        pet.engine.beginDrag()
        module.onFrame(pet, .05)
        assertEquals("拖动能打断进食", "rice=1 feeding=idle", module.diagnostics())
        assertEquals("打断之后碗还在", 1, host.riceCount())
        assertEquals("打断之后不再继续吃", bitesWhenCaught, host.bites.size)
    }

    @Test
    fun `dragging the bowl away also interrupts the meal`() {
        host.spawnRice()
        module.onFrame(pet, .05)
        val dragged = host.bowl.first().copy(dragging = true)
        host.bowl[0] = dragged
        module.onFrame(pet, .05)
        assertEquals("rice=1 feeding=idle", module.diagnostics())
    }

    @Test
    fun `walks towards a bowl that is out of reach`() {
        pet.engine.resize(800.0, 600.0)
        host.bowl += RiceSnapshot(9, 600.0, 300.0, settled = true, dragging = false, remaining = 1.0)
        pet.engine.advance(.05)
        pet.engine.advance(.05)
        module.onFrame(pet, .05)
        assertTrue("该朝碗走过去", pet.engine.isMoving)
        assertTrue("还没到就不该开始吃", module.diagnostics().endsWith("feeding=idle"))
    }

    @Test
    fun `a bowl out of vertical reach is not eaten`() {
        pet.engine.resize(800.0, 600.0)
        // 正上方很远处：横向够得着，纵向够不着（真人把碗拖到屏幕顶就是这个情形）。
        host.bowl += RiceSnapshot(5, 60.0, -400.0, settled = true, dragging = false, remaining = 1.0)
        repeat(5) { module.onFrame(pet, .05) }
        assertTrue("纵向够不着就不该开吃", module.diagnostics().endsWith("feeding=idle"))
        assertEquals("也不该把碗收走", 1, host.riceCount())
    }

    @Test
    fun `a bowl that lands on the pet is swallowed at once`() {
        // 碰撞即食（需求 5）：AABB 在世界坐标里一相交就当场吞掉，不再慢慢咬。
        host.bowl += RiceSnapshot(4, 100.0, 200.0, settled = false, dragging = false, remaining = 1.0)
        module.onFrame(pet, .05)
        assertEquals("砸到身上就当场收走", 0, host.riceCount())
        assertTrue("也要演进食", pet.engine.isHolding)
        assertEquals("砸中也要播真·吃白饭", "eat", pet.engine.clip.group)
        assertTrue("砸中那种吃法没有「一口一口」", host.bites.isEmpty())
        assertEquals("rice=0 feeding=eating", module.diagnostics())
    }

    @Test
    fun `a companion eats a bowl on the world floor line`() {
        // 真机反馈：分身走到白饭上也吃不到——以前判定只对本体成立。
        // 现在世界坐标统一（分身按自己的比例换算进来），分身一样吃得到。
        val baby = FakeHost.pet(3)
        place(baby)
        fall(baby)
        // 碗停在世界地板线上（碗底贴地 = 600），横向刚好贴着分身身体框外侧：
        // 不相交（所以走「慢慢吃」而不是碰撞即食），但仍落在够得着的 150 之内。
        // 位置按分身的比例算出来，比例改了也不会悄悄失效。
        val ratio = host.scaleRatio(baby)
        val bodyRight = 216.0 * ratio
        val bowlX = bodyRight + 6.0
        val bowlY = 600.0 - 104.0
        val petCenterX = bodyRight / 2
        assertTrue("测试前提：横向要够得着", abs(bowlX + 60.0 - petCenterX) <= 150.0)
        assertTrue("测试前提：不能和身体框相交", bowlX >= bodyRight)
        host.bowl += RiceSnapshot(7, bowlX, bowlY, settled = true, dragging = false, remaining = 1.0)
        module.onFrame(baby, .05)
        assertEquals("分身要开始吃，而且播的是同一段真动画", "eat", baby.engine.clip.group)
        module.onFrame(baby, .05)
        assertTrue("米堆要被分身一点点吃掉", host.bites.isNotEmpty())
        assertTrue("分身要按住进食姿势", baby.engine.isHolding)
        assertEquals("碗还在桌上（在吃，不是砸中）", 1, host.riceCount())
        assertTrue("本体没被牵连", module.diagnostics().endsWith("feeding=idle"))
    }

    @Test
    fun `a bowl that falls onto a companion is swallowed in world space`() {
        val baby = FakeHost.pet(3)
        place(baby)
        fall(baby)
        // 直接落在分身身上：世界坐标 AABB 相交 → 当场吞掉。
        host.bowl += RiceSnapshot(8, 40.0, 500.0, settled = false, dragging = false, remaining = 1.0)
        module.onFrame(baby, .05)
        assertEquals("分身也要能吞掉砸中它的白饭", 0, host.riceCount())
        assertTrue("并且演进食", baby.engine.isHolding)
    }

    @Test
    fun `disabling the module clears the table`() {
        host.spawnRice()
        module.disable()
        assertEquals(0, host.riceCount())
        assertEquals(1, host.riceClearCalls)
    }

    /**
     * 用户 2026-10-24 回炉（问题 2 二轮）：进食期间**不许再触发 Q 弹**。
     *
     * 真机 dump 早就显示进食时 `v=0,0`、`y` 恒定、`suspended=true`、渲染漂移 `drift=0`，
     * 可用户肉眼看还是在弹。真凶是这条：进食分支每 [SQUASH_EVERY]（0.45 秒）调一次
     * `host.squash()`，2.4 秒的进食会压 5 次；`Squash` 每次把高度压掉 15%（270px 的
     * 精灵 = 40px）再弹回，且锚在底部中心——**物理坐标一动不动，画面却在一压一弹**。
     * Q 弹在 PC 端是「点击反馈」（`pet/pet_sprite.py::_squashed_rect`），叠在本身就有
     * 咀嚼起伏的吃食动画上就是双重弹跳，正是用户说的「喂食依然有弹跳」。
     */
    @Test
    fun `eating never squashes the pet`() {
        host.spawnRice()
        module.onFrame(pet, .05)
        assertEquals("rice=1 feeding=eating", module.diagnostics())
        assertTrue("进食姿势要按上", pet.engine.isHolding)
        host.squashed.clear()
        // 整整 3 秒（进食 2.4s + 余量），旧代码会在这段里压 6 次。
        frames(60)
        assertEquals("进食期间一次 Q 弹都不许有", 0, host.squashed.size)
    }

    /**
     * 用户 2026-10-24 指定的用例（空中喂食卡顿）：**在半空开始吃食必须当场冻结**。
     *
     * 场景：宠物悬在半空（`y` 远高于地板线）且正在下落，白饭砸到身上触发「碰撞即食」。
     * 旧实现的 `holdStill()` 对空中姿势是**主动下沉**（`PHYSICS_HOLD_DESCENT = 900` px/s，
     * 一路降到地板线），于是进食期间宠物一边被按住姿势、一边以 900px/s 往下掉，
     * 窗口每帧重排 → 看起来就是「空中吃食卡顿 / 闪现」。
     *
     * 现在要求：`startEating()` 的**第一行**就挂起物理，速度当场归零；
     * 之后无论多少帧，`y` 一动不动（原地悬空吃）。
     */
    @Test
    fun test_EatingInAir_SuspendsImmediately() {
        val pet = FakeHost.pet(0)
        place(pet)                        // 800x600 世界 → 地板线 = 600 - 270 = 330
        // 半空 + 正在下落：先拎到空中，再喂一个向下的冲量（nudge 会切 THROWN，
        // 所以下面用 eatNowForTest 直接进吃食，绕开「只有 IDLE 才检测」的前置判断）。
        pet.engine.placeAt(100.0, 120.0)
        pet.engine.nudge(0.0, 0.0, 0.0, 900.0)
        val airY = pet.engine.y
        assertTrue("测试前提：宠物确实悬空（y=$airY，地板线=330）", pet.engine.airborne)
        assertTrue("测试前提：确实带着下落速度", pet.engine.vy > 0.0)

        module.eatNowForTest(pet, 9, swallowed = true)

        assertTrue("吃食姿势要按上", pet.engine.isHolding)
        assertTrue("物理必须已挂起", pet.engine.physicsSuspended)
        assertEquals("startEating 第一行就该挂起：vx 必须当场为 0", 0.0, pet.engine.vx, 1e-9)
        assertEquals("startEating 第一行就该挂起：vy 必须当场为 0（不许留着下落速度）",
            0.0, pet.engine.vy, 1e-9)

        // 接下来半秒（10 帧）坐标不许再动
        repeat(10) { pet.engine.advance(.05) }
        assertEquals("空中吃食要原地冻结：y 不许继续下落", airY, pet.engine.y, 1e-9)
        assertEquals("冻结期间 vx 恒为 0", 0.0, pet.engine.vx, 1e-9)
        assertEquals("冻结期间 vy 恒为 0", 0.0, pet.engine.vy, 1e-9)
    }

    /**
     * 死命令（用户 2026-11-07）：吸附态进食 3 秒超时强制回 IDLE。
     *
     * 用假时钟把「墙钟」推过 3 秒，而不是靠累加帧时间——卡死场景常常伴随丢帧，
     * 累加式的看门狗会跟着一起卡住。
     */
    @Test
    fun `attached eating is force finished only when the meal stalls`() {
        val pet = FakeHost.pet(0)
        place(pet)
        pet.engine.edgePinned = true
        module.eatNowForTest(pet, 9, swallowed = true)
        assertEquals("前提：确实进进食了", "rice=0 feeding=eating", module.diagnostics())

        // dsh111：窗口下限 20 秒，且正常推进每帧续命 —— 19.9 秒仍在吃是**正确**的
        host.clock += 19_900L
        module.onFrame(pet, .05)
        assertEquals("19.9 秒还在正常推进，不许收", "rice=0 feeding=eating", module.diagnostics())
        assertTrue("吸附态仍要挂起物理", pet.engine.physicsSuspended)

        // 真正的卡住：墙钟跳过一个完整窗口、期间零帧
        host.clock += 21_000L
        module.onFrame(pet, .05)
        assertEquals("卡住超过窗口必须强制回 IDLE", "rice=0 feeding=idle", module.diagnostics())
        assertTrue("收尾后吸附态仍不许恢复重力", pet.engine.physicsSuspended)
    }

    @Test
    fun `an unattached meal is not force finished by the watchdog`() {
        val pet = FakeHost.pet(0)
        place(pet)
        module.eatNowForTest(pet, 9, swallowed = true)
        host.clock += 5_000L       // 远超 3 秒，但它没吸附：看门狗不参与
        module.onFrame(pet, .05)
        assertEquals("非吸附态走正常 2.4 秒计时，不吃看门狗", "rice=0 feeding=eating", module.diagnostics())
    }

    /**
     * R11/R16/R18（用户 2026-11-07 真机 Bug 1）：吸附态吃完**仍吸在原地**。
     *
     * 真实事故形状：吸附态点喂食 → 菜单关闭时对 menuFrozen 全体 `resumePhysics()` →
     * 宠物直接从墙上掉下来。现在引擎侧对贴墙态拒绝解挂，这条用例钉死"吃完不解挂"。
     */
    @Test
    fun `an attached meal keeps the pet pinned after it finishes`() {
        val pet = FakeHost.pet(0)
        place(pet)
        pet.engine.edgePinned = true
        pet.engine.suspendPhysics()
        val pinnedY = pet.engine.y
        module.eatNowForTest(pet, 9, swallowed = true)
        assertTrue("开吃时物理必须挂起", pet.engine.physicsSuspended)

        // 菜单关闭那条路：服务会尝试解挂（现在引擎侧应拒绝）
        pet.engine.resumePhysics()
        assertTrue("贴墙态下解挂必须是 no-op", pet.engine.physicsSuspended)

        // 走完 2.4 秒进食窗口
        repeat(60) { module.onFrame(pet, .05) }
        assertEquals("吃完回 IDLE", "rice=0 feeding=idle", module.diagnostics())
        assertTrue("吃完仍贴墙", pet.engine.edgePinned)
        assertTrue("吃完仍挂起物理，不许掉下来", pet.engine.physicsSuspended)
        assertEquals("y 一点都不能动", pinnedY, pet.engine.y, 1e-9)
    }

    /**
     * dsh110-1（真机 100% 必现）：吸附态从菜单喂食，吃完卡死在喂食动画最后一帧。
     *
     * 两道闸门叠在一起：菜单姿态（dsh236 前是 `menuHold` 整帧冻结）、进食又按住姿势。
     * 用户死命令：「看门狗必须是最高优先级，只要超时，强制解除所有冻结，并 transitionTo(IDLE)」。
     * 所以这里要验的不是"timer 到点"，而是**冻结状态下看门狗照样能收摊**。
     *
     * dsh237 起菜单不再冻结，但「姿态被覆盖 + 墙钟推进」这个形状仍然存在（`menuPose` / `holdPose`），
     * 所以用例保留、只把闸门从 `menuHold` 换成 `menuPose`。
     */
    @Test
    fun `the watchdog breaks the menu pose and ends an attached meal`() {
        place(pet)
        fall(pet)
        pet.engine.edgePinned = true
        pet.engine.suspendPhysics()
        // 菜单正开着（姿态被悬空反馈覆盖），此时进食已经开始
        pet.engine.setMenuPose(ClipSpec("menu_drag", "drag", 24.0, 240))
        assertNotNull("前提：姿态覆盖生效", pet.engine.menuPose)
        module.eatNowForTest(pet, 7, swallowed = true)
        assertTrue(module.isEating(0))

        // 卡住 = 帧断流：墙钟推进 21 秒却没有一次正常推进
        host.clock += 21_000L
        module.onFrame(pet, .05)

        assertNull("看门狗必须清掉姿态覆盖", pet.engine.menuPose)
        assertEquals("必须强制回 IDLE，不许卡在最后一帧", PetMode.IDLE, pet.engine.mode)
        assertFalse("模块侧也要退出进食", module.isEating(0))
        assertTrue("但仍贴在墙上", pet.engine.edgePinned)
        assertTrue("仍挂起物理，不许掉下来", pet.engine.physicsSuspended)
    }

    /**
     * dsh111（真机「动画被腰斩」）：5 秒的正常吃食动画，看门狗**一秒都不许打断**。
     *
     * dsh110 把窗口定成 3 秒且不续命，真机上 241 帧的吃食片播到 50% 就被 forceIdle 掉。
     * 现在窗口 = `max(20 秒, 片长 × 1.5)`，并且每帧正常推进都续命。
     */
    @Test
    fun `a five second meal plays to the end instead of being cut at half`() {
        val long = FakeHost.petWithEatSeconds(5.0)
        host.pets += long
        place(long)
        fall(long)
        long.engine.edgePinned = true
        long.engine.suspendPhysics()
        module.eatNowForTest(long, 11, swallowed = true)
        // 进食总时长跟着片子走：5 秒片 - 跳过起手 0.7 秒 = 4.3 秒（正好从 0.7 秒播到片尾）
        assertEquals("进食总时长必须跟着片子走", 4.3, module.mealSecondsForTest(long.id) ?: 0.0, 1e-6)

        // 走 4.2 秒（84 帧 × 50ms，墙钟与引擎同步推进）：一秒都不许被看门狗打断
        repeat(84) {
            host.clock += 50L
            long.engine.advance(.05)
            module.onFrame(long, .05)
        }
        assertTrue("4.2 秒时动画还在播，绝不能被腰斩", module.isEating(long.id))
        assertEquals("姿势也得还在 CLICK 上（没被 forceIdle 打回待机）", PetMode.CLICK, long.engine.mode)

        // 把最后一点点走完，正常收尾（hold 比进食窗口多 POSE_SLACK，留够帧数让它到期）
        repeat(12) {
            host.clock += 50L
            long.engine.advance(.05)
            module.onFrame(long, .05)
        }
        assertFalse("片子播完就自然收尾", module.isEating(long.id))
        assertEquals("自然收尾也回待机", PetMode.IDLE, long.engine.mode)
        assertTrue("仍贴在墙上", long.engine.edgePinned)
    }

    /** 看门狗只兜「卡住」：正常推进多久都不该撞线（窗口 = max(20 秒, 片长 × 1.5)）。 */
    @Test
    fun `the watchdog is refreshed by progress and only fires on a stall`() {
        val long = FakeHost.petWithEatSeconds(30.0)
        host.pets += long
        place(long)
        fall(long)
        long.engine.edgePinned = true
        long.engine.suspendPhysics()
        module.eatNowForTest(long, 12, swallowed = true)

        // 25 秒正常推进（500 帧）：总时长远超 20 秒下限，但每帧都在续命，不许触发
        repeat(500) {
            host.clock += 50L
            long.engine.advance(.05)
            module.onFrame(long, .05)
        }
        assertTrue("一直有进度就不许打断", module.isEating(long.id))

        // 真正的卡住：墙钟跳过一个完整窗口（30 秒片 → 45 秒窗口）、期间零帧
        host.clock += 46_000L
        module.onFrame(long, .05)
        assertFalse("完全不推进才允许收摊", module.isEating(long.id))
        assertEquals(PetMode.IDLE, long.engine.mode)
    }

    /** 普通（非吸附）进食不该被这只看门狗提前收掉。 */
    @Test
    fun `the watchdog only applies to attached meals`() {
        place(pet)
        fall(pet)
        pet.engine.edgePinned = false
        module.eatNowForTest(pet, 8, swallowed = true)
        host.clock += 3_100L
        module.onFrame(pet, .05)
        assertTrue("非吸附态仍按 2.4 秒正常节奏吃", module.isEating(0))
    }
}