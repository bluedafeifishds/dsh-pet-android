package com.bigfish.dshpet

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class PetEngineTest {
    private val clips = listOf(
        ClipSpec("idle", "idle", 24.0, 24),
        ClipSpec("turn", "turn", 24.0, 12),
        ClipSpec("walk", "move", 24.0, 24, stride = 120.0),
        ClipSpec("click", "click", 24.0, 12),
        ClipSpec("drag", "drag", 24.0, 24),
    )
    private fun engine() = PetEngine(clips, random = kotlin.random.Random(7)).apply {
        resize(300.0, 600.0)
        restorePosition(.5, .5)
    }

    @Test fun clickPlaysOnceThenReturnsToIdle() {
        val e = engine()
        e.click()
        assertEquals(PetMode.CLICK, e.mode)
        repeat(20) { e.advance(.05) }
        assertEquals(PetMode.IDLE, e.mode)
    }

    /**
     * dsh108 Bug 1 的唯一闸门：贴墙态下 `resumePhysics()` 必须是 no-op。
     *
     * 贴墙的"冻住"本来就靠 `physicsSuspended`（settle 首句直接 holdStill），
     * 所以历史上菜单关闭时那句无脑 `resumePhysics()` 等于把宠物从墙上放下来。
     */
    @Test fun resumingPhysicsIsRefusedWhilePinnedToAWall() {
        val e = engine()
        e.edgePinned = true
        e.suspendPhysics()
        e.resumePhysics()
        assertTrue("贴墙态不许被解挂，否则当场掉下来", e.physicsSuspended)
        // 也不能靠"解挂后不掉"来蒙混：真的跑一帧，y 必须一点不动。
        val y = e.y
        repeat(30) { e.advance(1.0 / 60) }
        assertEquals("贴墙 0.5 秒后 y 必须原封不动", y, e.y, 1e-9)
    }

    @Test fun releaseFromTopStillDetachesAndFalls() {
        // 顺序陷阱：resumePhysics 现在对贴墙态是 no-op，releaseFromTop 必须先清 pin 再解挂。
        val e = engine()
        e.edgePinned = true
        e.suspendPhysics()
        e.releaseFromTop(10.0)
        assertFalse("出岛必须解除贴墙", e.edgePinned)
        assertFalse("出岛必须恢复物理", e.physicsSuspended)
        val y = e.y
        repeat(10) { e.advance(1.0 / 60) }
        assertTrue("解挂后应该往下掉", e.y > y)
    }

    /**
     * 用户 2026-10-24 方案 A：**按下的那一刻不许换姿势、不许改窗口尺寸**，滑过 slop 之后才换。
     *
     * 起因：窗口矩形=当前 clip 的外接框，idle 252×274 → drag 264×308（真实素材 crop），
     * 一换就是一次跨进程 `updateViewLayout`。原先手指一按下就换，于是「按下」这一瞬间
     * 就要付 relayout 的钱，表现为起手顿一下；而按下多半只是想点它或长按出菜单。
     *
     * 断言用 `WindowGeometry.rotation` 算真实窗口宽高（不是只看 clip id），
     * 保证「尺寸不变」是**几何上**成立，而不是靠代理指标。
     */
    @Test fun pressingOnlyHoldsThePetAndLeavesTheWindowSizeAlone() {
        // 真实素材的 crop：idle 252×274、drag 264×308（差 12×34，正是起手 relayout 的来源）
        val assetClips = listOf(
            ClipSpec("idle_979fb57debe4", "idle", 24.0, 24,
                crop = SourceBox(194.0, 58.0, 446.0, 332.0)),
            ClipSpec("drag_6a53a5754f4a", "drag", 24.0, 24,
                crop = SourceBox(188.0, 24.0, 452.0, 332.0)),
        )
        val e = PetEngine(assetClips, random = kotlin.random.Random(7)).apply {
            resize(300.0, 600.0)
            restorePosition(.5, .5)
        }
        val body = SourceBox(212.0, 60.0, 428.0, 330.0)     // manifest 的 body_box
        fun windowOf(clip: ClipSpec): Pair<Int, Int> {
            val frame = WindowGeometry.rotation(body, clip.crop, 1.0, 0.0)
            return frame.width to frame.height
        }

        val idle = e.clip
        val idleWindow = windowOf(idle)
        val dragWindow = windowOf(assetClips.first { it.group == "drag" })
        assertNotEquals("前提：两段动画的窗口尺寸本来就不同（否则这条测试没有意义）",
            idleWindow, dragWindow)

        e.beginDrag()                                        // ← ACTION_DOWN
        assertEquals("按下只是摁住，贴图必须还是原来那张", idle.id, e.clip.id)
        assertEquals("按下时窗口尺寸一个像素都不许变", idleWindow, windowOf(e.clip))
        assertEquals("物理必须停住", PetMode.DRAG, e.mode)
        assertEquals("按住时横向速度归零", 0.0, e.vx, 1e-9)
        assertEquals("按住时纵向速度归零", 0.0, e.vy, 1e-9)

        e.startDragPose()                                    // ← ACTION_MOVE 越过 slop
        assertEquals("这时才换成 drag 贴图", "drag", e.clip.group)
        assertEquals("窗口尺寸到这一刻才变——这正是被手指运动掩盖的那次 relayout",
            dragWindow, windowOf(e.clip))
    }

    @Test fun holdPoseKeepsTheClipAndCanSkipTheStillLeadIn() {
        val e = engine()
        assertFalse("组不存在要老实返回 false，模块才能退回待机姿势", e.holdPose("eat", 1.0))
        assertTrue(e.holdPose("idle", 1.0, "idle"))
        assertEquals(PetMode.CLICK, e.mode)
        assertTrue(e.isHolding)
        assertEquals("不跳过就从第一帧演起", 0, e.frameIndex)
        // 跳过片头：24 帧 1 秒的片子，跳 .5 秒就是第 13 帧。
        assertTrue(e.holdPose("idle", 1.0, "idle", .5))
        assertEquals(12, e.frameIndex)
        // 跳过量大于片长时不能落到「最后一帧之后」变成定格。
        assertTrue(e.holdPose("idle", 1.0, "idle", 99.0))
        assertTrue(e.frameIndex <= 23)
    }

    /**
     * 用户 2026-10-25「死磕跟手性」：**位置必须从第一个 MOVE 就跟**，不能等换贴图。
     *
     * 真机打点证明延迟来自 TouchSlop 是「距离」——慢速起步走完 21px 要 120ms，
     * 这 120ms 里宠物纹丝不动，然后猛地跳过去。修法是把「位移」和「换姿势」解耦：
     * 位移立刻开始，姿势照旧等越线。这条测试钉的就是这个解耦：
     * ①还没换贴图时 dragTo 就必须生效；②换贴图那一刻不许把位置弹回去。
     */
    @Test fun draggingFollowsTheFingerBeforeThePoseIsSwitched() {
        val e = engine()
        e.beginDrag()
        e.dragTo(120.0, 200.0)
        assertEquals("换贴图之前就得能移动（零死区）", 120.0, e.x, 1e-9)
        assertEquals("贴图仍是待机，窗口尺寸不动", "idle", e.clip.group)

        e.startDragPose()
        assertEquals("越过 slop 才换 drag 贴图", "drag", e.clip.group)
        assertEquals("换贴图不许把宠物弹回起手位置", 120.0, e.x, 1e-9)
        assertEquals(200.0, e.y, 1e-9)
    }

    @Test fun draggingOwnsPositionAndReleaseClampsSpeed() {
        val e = engine()
        e.beginDrag()
        e.dragTo(1000.0, -200.0)
        e.advance(.05)
        assertEquals(300.0, e.x, .001)
        assertEquals(0.0, e.y, .001)
        e.release(100000.0, -100000.0)
        assertEquals(PetMode.THROWN, e.mode)
        assertTrue(kotlin.math.hypot(e.vx, e.vy) <= 4800.01)
    }

    @Test fun throwSettlesAndAlwaysStaysInBounds() {
        val e = engine()
        e.beginDrag()
        e.release(650.0, -500.0)
        repeat(1200) {
            e.advance(1.0 / 60)
            assertTrue(e.x in 0.0..300.0 && e.y in 0.0..600.0)
        }
        assertNotEquals(PetMode.THROWN, e.mode)
    }

    @Test fun pauseAndScreenOffFreezeWithoutCatchingUp() {
        val e = engine()
        e.beginDrag()
        e.release(300.0, 200.0)
        e.paused = true
        val x = e.x
        val y = e.y
        e.advance(60.0)
        assertEquals(x, e.x, 0.0)
        assertEquals(y, e.y, 0.0)
        e.paused = false
        e.advance(.016)
        assertTrue(kotlin.math.abs(e.x - x) < 10)
    }

    @Test fun rotationPreservesRelativePositionAndHandlesZeroBounds() {
        val e = engine()
        e.restorePosition(.25, .75)
        e.resize(600.0, 300.0)
        assertEquals(150.0, e.x, .001)
        assertEquals(225.0, e.y, .001)
        e.resize(0.0, 0.0)
        assertEquals(0.0, e.x, 0.0)
        assertEquals(0.0, e.y, 0.0)
    }

    @Test fun disablingWanderKeepsPetStillAfterIdleCycles() {
        val e = engine()
        e.wander = false
        val x = e.x
        repeat(300) { e.advance(.05) }
        assertEquals(x, e.x, 0.0)
    }

    @Test fun desktopThrowReferenceMatchesMobileIntegration() {
        val result = ThrowMath.step(100.0, 200.0, 400.0, -300.0, .016,
            300.0, 600.0)
        assertEquals(106.4, result.x, .0001)
        assertEquals(195.5584, result.y, .0001)
        assertEquals(-277.6, result.vy, .0001)
    }

    @Test fun aPetLeftInMidAirFallsBackToTheFloor() {
        // 真机反馈的状态机死锁：误触悬浮/被分身挤到半空之后，宠物「下不来也吃不到饭」。
        // 桌宠只横向走动，所以重力必须替它收尾。
        val e = engine()
        e.beginDrag()
        e.dragTo(150.0, 120.0)
        e.cancelDrag()
        assertEquals("松手时还在半空", 120.0, e.y, .001)
        repeat(200) { e.advance(1.0 / 60) }
        assertEquals("重力要把它拉回地板线", 600.0, e.y, .5)
        assertNotEquals(PetMode.THROWN, e.mode)
    }

    @Test fun aPetDroppedFromMidAirGuardsItsHead() {
        // 需求 2：空中下坠要缩成一团护住头，落地静止后自动展开。
        val e = engine()
        e.beginDrag()
        e.dragTo(150.0, 100.0)
        e.cancelDrag()
        assertTrue("松手时确实悬在半空", e.airborne)
        assertFalse("刚松手还没坠起来", e.guarding)
        repeat(30) { e.advance(1.0 / 60) }
        assertEquals("半秒后 vy ≈ 700", 700.0, e.vy, 2.0)
        assertTrue("下坠中要护住头", e.guarding)
        repeat(300) { e.advance(1.0 / 60) }
        assertEquals(600.0, e.y, .5)
        assertFalse("落地静止后要展开", e.guarding)
    }

    @Test fun aThrownPetGuardsForTheWholeFlight() {
        val e = engine()
        // 这条只关心「飞行中护头、落地展开」，所以关掉游走：否则 15 秒处宠物可能
        // 已经恢复走动（旧实现靠固定帧数恰好撞上 IDLE，属于偶然通过，别依赖它）。
        e.wander = false
        e.beginDrag()
        e.dragTo(150.0, 300.0)
        e.release(900.0, -1200.0)
        assertEquals(PetMode.THROWN, e.mode)
        assertTrue("被扔出去就是在空中，立刻护头", e.guarding)
        repeat(900) { e.advance(1.0 / 60) }
        assertEquals(PetMode.IDLE, e.mode)
        assertFalse("落地之后展开", e.guarding)
    }

    @Test fun aGroundedPetNeverGuards() {
        val e = engine()
        // 落地要弹几次才停稳（restitution > 0）：1 秒时它还在半空回弹，
        // 断言「已落地」必须等到真的停稳。
        repeat(300) { e.advance(1.0 / 60) }
        assertEquals(600.0, e.y, .5)
        assertFalse(e.guarding)
        assertFalse(e.airborne)
    }

    @Test fun tiltingThePhoneSlidesThePetDownhill() {
        val e = engine()
        e.wander = false
        e.tiltX = .5
        e.tiltY = 1.0
        val x = e.x
        repeat(120) { e.advance(1.0 / 60) }
        assertTrue("往右倾斜就该往右滑：x=${e.x}", e.x > x)
        e.tiltX = 0.0
        e.tiltY = 1.0
    }

    // ---- 用户 2026-10-18 晚红牌：放弃旋转，只靠重力方向决定左右镜像 ----------------------

    @Test fun gravityAloneDecidesWhichWayThePetFaces() {
        // 静止时朝向听重力横向分量：手机往右倒 → 看向右；往左倒 → 看向左。
        // 这是「不做旋转、只翻镜像」之后唯一还在跟随重力的东西。
        val e = engine()
        e.wander = false
        e.tiltX = .5
        repeat(3) { e.advance(1.0 / 60) }
        assertTrue("往右倒就该朝右", e.facingRight)
        e.tiltX = -.5
        repeat(3) { e.advance(1.0 / 60) }
        assertFalse("往左倒就该朝左", e.facingRight)
    }

    @Test fun aLevelPhoneNeverFlipsTheFacing() {
        // 平放时加速度计噪声不该让宠物左右抽风：死区之内朝向一动不动。
        val e = engine()
        e.wander = false
        e.tiltX = -.5
        repeat(3) { e.advance(1.0 / 60) }
        assertFalse(e.facingRight)
        // 噪声级别（0.02~0.05）远在死区 FACING_DEAD_ZONE=0.12 之内。
        repeat(200) {
            e.tiltX = if (it % 2 == 0) .05 else -.05
            e.advance(1.0 / 60)
        }
        assertFalse("噪声不许把朝向掰过去", e.facingRight)
    }

    @Test fun aThrownPetLandsOnASupportInsteadOfTheWorldFloor() {
        // 批1「落脚面」：砸在面上就等于落地（PC 的 _settle_supported 语义），
        // 否则 thrown 会一直挂着、行为机不回绑（桌面版为这个洞专门修过）。
        val e = engine()
        val body = SourceBox(0.0, 0.0, 40.0, 50.0)
        e.resize(300.0, 600.0, body)
        e.supports = listOf(Support("ledge", -10.0, 400.0, 200.0))
        e.beginDrag()
        e.dragTo(120.0, 100.0)          // 吊在面之上（脚底 150 < 面 200）
        e.release(0.0, 0.0)             // 原地放下，交给重力
        repeat(240) { e.advance(1.0 / 60) }
        assertEquals("落在面上就该结束抛掷", PetMode.IDLE, e.mode)
        assertEquals("身体顶停在 面200 - 身高50", 150.0, e.y, 1.0)
        assertTrue("正踩在落脚面上", e.floorY < e.worldBottom)
        // 站在落脚面上不算悬空（否则护头姿势退不掉、真机 dump 也会一直报 airborne=true）。
        assertFalse("站在面上不是悬空", e.airborne)
        assertFalse("站在面上不该护头", e.guarding)
    }

    @Test fun withoutABodyBoxSupportsAreIgnoredSoNothingRegresses() {
        // 分身早期/单测没给 body_box 时，落脚面必须自动失效、退回只有世界底边的旧路径。
        val e = engine()
        e.supports = listOf(Support("ledge", -10.0, 400.0, 200.0))
        e.beginDrag()
        e.dragTo(120.0, 100.0)
        e.release(0.0, 0.0)
        repeat(240) { e.advance(1.0 / 60) }
        assertEquals(600.0, e.y, 1.0)
        assertEquals(600.0, e.floorY, 1e-9)
    }

    @Test fun aThrowEndsWithOneAndAHalfSecondsOfDizziness() {
        // 用户定调：被扔出去落地后晕 1.5 秒（摇摆+减速，零新素材）。
        val e = engine()
        e.beginDrag()
        e.dragTo(150.0, 200.0)
        e.release(900.0, -1200.0)
        assertEquals("扔出去了", PetMode.THROWN, e.mode)
        assertEquals("飞行中还没晕", 0.0, e.dizzy, 1e-12)
        // 一帧一帧走到**落地那一帧**（不能一口气跑完 900 帧：1.5 秒眩晕早跑完了）。
        var frames = 0
        while (e.mode == PetMode.THROWN && frames < 900) { e.advance(1.0 / 60); frames++ }
        assertEquals("落地了", PetMode.IDLE, e.mode)
        assertTrue("落地那一刻眩晕是满的（1.5s）", e.dizzy > 1.4)
        // 再过 1 秒仍然晕着，1.5 秒后归零。
        repeat(60) { e.advance(1.0 / 60) }
        assertTrue("1 秒时还晕着", e.dizzy > 0.0)
        repeat(40) { e.advance(1.0 / 60) }
        assertEquals("1.5 秒到点归零", 0.0, e.dizzy, 1e-12)
    }

    @Test fun puttingThePetDownGentlyDoesNotMakeItDizzy() {
        // 「原地放下」（release 被 ThrowMath 判为不够快）不算抛掷，不该晕。
        val e = engine()
        e.beginDrag()
        e.dragTo(150.0, 300.0)
        e.release(0.0, 0.0)
        assertEquals(PetMode.IDLE, e.mode)
        repeat(300) { e.advance(1.0 / 60) }
        assertEquals(0.0, e.dizzy, 1e-12)
    }

    @Test fun walkingDirectionBeatsGravityWhileThePetIsWalking() {
        // 走路（MOVE/TURN）时朝向归 walk/turn：否则手机一歪，物理 vx 被重力推成正的，
        // 走路动画就倒着播了。注意这里 wander 保持默认 true——命令走过去要先转身。
        val e = engine()
        e.tiltX = .5
        // 先待机到超过「饭来了就过去」的闸门（INTERRUPT_IDLE=.6s），命令才生效。
        repeat(40) { e.advance(1.0 / 60) }
        assertTrue("静止时朝重力那侧", e.facingRight)
        assertTrue("命令它往左走", e.approachStep(e.x - 120.0))
        repeat(45) { e.advance(1.0 / 60) }   // 转身 0.5s + 走了 0.25s
        assertEquals(PetMode.MOVE, e.mode)
        assertFalse("走路时朝向由走动方向决定，不受重力干扰", e.facingRight)
    }

    // ---- Bug-01 喂食剧烈弹跳（P0）----------------------------------------

    /**
     * 进食期间必须「按住在原地」：贴墙 + 手机横倒时，改前 `settle` 每帧仍跑物理，
     * 撞墙那一帧被 [WALL_BOUNCE]=240 打进 vx，宠物一边吃一边横冲直撞 = 用户报的剧烈弹跳。
     */
    @Test fun eatingSuspendsBounceSoThePetStaysPut() {
        val e = engine()
        e.wander = false
        e.tiltX = .9          // 手机往右倒：重力一直把宠物按向右墙
        e.tiltY = .4
        e.restorePosition(.99, 1.0)   // 贴右墙、站在地板线上
        e.advance(1.0 / 60)
        val x0 = e.x
        assertTrue("起手就贴在墙边", x0 > 290.0)
        assertTrue("进食姿势", e.holdPose("idle", 3.0, "idle"))
        e.suspendPhysics()
        repeat(180) { e.advance(1.0 / 60) }
        assertTrue("进食期间不许被墙弹打飞：x 漂移 ${abs(e.x - x0)}", abs(e.x - x0) <= 6.0)
        assertEquals("横速被平滑收掉", 0.0, abs(e.vx), 1.0)
        assertEquals("竖速被平滑收掉", 0.0, abs(e.vy), 1.0)
        assertEquals("还在吃", PetMode.CLICK, e.mode)
    }

    /**
     * 用户 2026-10-24 回炉（问题 2）：进食期间**直接把 vx/vy 设 0**，不是「指数平滑收掉」——
     * 平滑每帧只乘一个衰减系数，会留下残余速度，真机上就是「贴地还在慢慢蹭」的观感。
     */
    @Test fun eatingForcesVelocityToZeroImmediately() {
        val e = engine()
        e.wander = false
        e.restorePosition(.5, 1.0)            // 站在地板线上（贴地不会下落，竖速才能是 0）
        e.beginDrag()
        e.release(900.0, 0.0)                 // 横速：贴墙被 WALL_BOUNCE 打飞的那种起手
        assertTrue("起手得有速度，否则这条测试没意义", abs(e.vx) > 100.0)
        assertTrue("进食姿势", e.holdPose("idle", 3.0, "idle"))
        e.suspendPhysics()
        e.advance(1.0 / 60)
        assertEquals("进食第一帧横速就必须是 0", 0.0, e.vx, 1e-9)
        assertEquals("进食第一帧竖速就必须是 0", 0.0, e.vy, 1e-9)
    }

    /**
     * `dsh295`（用户 2026-12-02）：「开启全局重力（陀螺仪方向）后，桌宠到边缘后会自动把反弹」。
     *
     * 同一套起手条件（手机往右倒 + 起手贴右墙），改前会被
     * `minWallBounce = WALL_BOUNCE * gravityMul` 每帧踹一脚 ⇒ 实测漂移约 14 世界px；
     * 现在 `minWallBounce = 0.0`，贴着墙被重力按着就**停在那儿**（漂移 ≤6px）。
     *
     * 与 [eatingSuspendsBounceSoThePetStaysPut] 成对：那条是"进食挂起时不动"，
     * 这条是"**没挂起**时也不弹" —— 同一个用户观感，两个不同成因（挂起 vs 最小弹速）。
     * （旧版本曾有第二条逐行相同的用例 `withoutSuspensionTheSameSetupBouncesOffTheWall`，
     * 名字说"会弹"、断言是"不弹"，已合并到这里，别再拆回去。）
     */
    @Test fun leaningOnTheWallNoLongerBouncesOffIt() {
        val e = engine()
        e.wander = false
        e.tiltX = .9
        e.tiltY = .4
        e.restorePosition(.99, 1.0)
        e.advance(1.0 / 60)
        val x0 = e.x
        repeat(180) { e.advance(1.0 / 60) }
        assertTrue("贴着墙不许再被弹走：x 漂移 ${abs(e.x - x0)}", abs(e.x - x0) <= 6.0)
    }

    /** ① 轻推着滑到墙：贴住后横向速度被吃掉、停稳（不是被 240 的保底弹速打飞）。 */
    @Test fun aGentleNudgeIntoTheWallComesToRest() {
        val e = engine()
        e.wander = false
        e.restorePosition(.9, 1.0)     // 站在地板上、靠右墙
        e.beginDrag()
        e.release(60.0, 0.0)           // 很轻的横速：刚好能滑到墙
        repeat(180) { e.advance(1.0 / 60) }
        assertTrue("贴墙后横向必须停住，实测 vx=${e.vx}", abs(e.vx) < 1.0)
        assertTrue("应该还贴着右墙附近，实测 x=${e.x}", e.x >= 269.0)
    }

    /** ② 正常/高速撞墙：仍然反弹（`RicePhysics.BOUNCE = .68`），别把反弹一起关掉。 */
    @Test fun aFastHitIntoTheWallStillBounces() {
        val e = engine()
        e.wander = false
        e.restorePosition(.6, 1.0)
        e.beginDrag()
        e.release(900.0, 0.0)          // 向右墙冲
        var maxLeftSpeed = 0.0
        var hit = false
        repeat(120) {
            e.advance(1.0 / 60)
            if (e.vx < 0) {
                hit = true
                maxLeftSpeed = maxOf(maxLeftSpeed, abs(e.vx))
            }
        }
        assertTrue("必须真的撞到墙并反弹", hit)
        assertTrue("反弹速度要接近 900×0.68≈612，实测 $maxLeftSpeed",
            maxLeftSpeed > 300.0)
    }

    /** 退出进食必须把物理原样还回去：重力、反弹、边界一个都不许被改坏。 */
    @Test fun resumingPhysicsGivesGravityAndBounceBack() {
        val e = engine()
        e.wander = false
        e.restorePosition(.5, .2)     // 半空
        // 先自由落体到地板上：挂起现在是「原地冻结」（用户 2026-10-24），
        // 不能再指望它自己沉到地板再取基准值。
        repeat(300) { e.advance(1.0 / 60) }
        val grounded = e.y
        assertEquals("前提：已经落到世界底边", 600.0, grounded, 1.0)
        e.suspendPhysics()
        repeat(60) { e.advance(1.0 / 60) }
        assertEquals("挂起期间贴地不动", grounded, e.y, 1e-9)
        e.resumePhysics()
        repeat(120) { e.advance(1.0 / 60) }
        assertEquals("恢复后落回世界底边", 600.0, e.y, 1.0)
        assertEquals("速度没有残留", 0.0, abs(e.vy), 1.0)
    }

    /**
     * 用户 2026-10-24（空中喂食）：挂起 = **原地冻结**，不再「轻缓落下去」。
     *
     * 旧行为是悬空时按 900px/s 匀速下沉去够地板 —— 那正是「空中吃食卡顿/闪现」的成因：
     * 姿势被按住、身子却每帧往下挪，窗口跟着每帧重排。现在要求彻底停止重力计算。
     */
    @Test fun suspensionFreezesInMidAir() {
        val e = engine()
        e.wander = false
        e.restorePosition(.5, .2)          // 半空（y = 0.2 × 600 = 120，地板线 600）
        e.advance(1.0 / 60)
        val airY = e.y
        assertTrue("前提：确实悬在半空", airY < e.worldBottom - 1.0)
        e.suspendPhysics()
        assertEquals("挂起当场把速度清零", 0.0, abs(e.vy), 1e-9)
        repeat(180) { e.advance(1.0 / 60) }
        assertEquals("挂起期间原地冻结，一像素都不许下沉", airY, e.y, 1e-9)
        assertEquals("冻结期间速度恒为 0", 0.0, abs(e.vy), 1e-9)
    }

    // ---- Bug-04 生气叠加态（P0）------------------------------------------

    /** 生气只能用 `anger` 组那段动画；角色包没有这一组就老实返回 false。 */
    @Test fun angerNeedsItsOwnClipGroup() {
        val e = engine()
        assertFalse("测试片里没有 anger 组", e.anger(4.0))
        assertFalse(e.isAngry)
        val angry = PetEngine(clips + ClipSpec("angry", "anger", 24.0, 12),
            random = kotlin.random.Random(7)).apply { resize(300.0, 600.0) }
        assertTrue("有 anger 组就能演", angry.anger(4.0))
        assertTrue(angry.isAngry)
        assertEquals(PetMode.CLICK, angry.mode)
        assertEquals("anger", angry.clip.group)
    }

    /** 超时自动回待机并记 finish：不许僵在生气姿势上（旧实现会僵到片长 10 秒跑完）。 */
    @Test fun angerTimesOutBackToIdleAndCountsAsFinished() {
        val e = PetEngine(clips + ClipSpec("angry", "anger", 24.0, 12),
            random = kotlin.random.Random(7)).apply { resize(300.0, 600.0) }
        e.anger(2.0)
        repeat(60) { e.advance(1.0 / 60) }        // 1.0 秒
        assertTrue("1 秒时还在生气", e.isAngry)
        repeat(90) { e.advance(1.0 / 60) }        // 累计 2.5 秒
        assertFalse("2 秒到点就不气了", e.isAngry)
        assertEquals("到点回待机", PetMode.IDLE, e.mode)
        assertEquals(EndReason.FINISHED, e.lastEnd)
    }

    /** 点击是减压互动：生气中被打一下就收尾，改演日常回应的点击池。 */
    @Test fun clickingInterruptsAngerAndNeverPlaysTheAngryClip() {
        val e = PetEngine(clips + ClipSpec("angry", "anger", 24.0, 12),
            random = kotlin.random.Random(7)).apply { resize(300.0, 600.0) }
        e.anger(4.0)
        assertTrue(e.isAngry)
        e.click()
        assertFalse("点击打断生气", e.isAngry)
        assertEquals(EndReason.INTERRUPTED, e.lastEnd)
        assertEquals(PetMode.CLICK, e.mode)
        assertEquals("点击池只许日常回应", "click", e.clip.group)
        // 反复点也只能在点击池里转：生气那段不在这个池子里。
        repeat(50) {
            e.click()
            assertNotEquals("点击绝不能演生气", "anger", e.clip.group)
        }
    }

    /** 拖动打断生气，并记 interrupt（不是 finish）。 */
    @Test fun draggingInterruptsAnger() {
        val e = PetEngine(clips + ClipSpec("angry", "anger", 24.0, 12),
            random = kotlin.random.Random(7)).apply { resize(300.0, 600.0) }
        e.anger(4.0)
        e.beginDrag()
        assertFalse(e.isAngry)
        assertEquals(EndReason.INTERRUPTED, e.lastEnd)
        assertEquals(PetMode.DRAG, e.mode)
    }

    /** 正常走完的短动作记 finish，供「只允许在 finish 之后生气」的判断使用。 */
    @Test fun anActionThatRunsToTheEndCountsAsFinished() {
        val e = engine()
        assertEquals(EndReason.NONE, e.lastEnd)
        e.click()
        repeat(40) { e.advance(1.0 / 60) }   // 12 帧 @24fps = 0.5 秒，留足余量
        assertEquals(PetMode.IDLE, e.mode)
        assertEquals(EndReason.FINISHED, e.lastEnd)
    }

    /** 按住姿势的余量到点就必须松手回待机，不许僵住（旧实现的浮点残差会僵到片长跑完）。 */
    @Test fun aHeldPoseEndsOnTimeAndReturnsToIdle() {
        val e = engine()
        assertTrue(e.holdPose("idle", 0.5, "idle"))
        repeat(20) { e.advance(1.0 / 60) }   // 0.33s
        assertEquals("还在按住", PetMode.CLICK, e.mode)
        repeat(30) { e.advance(1.0 / 60) }   // 累计 0.83s
        assertEquals("0.5 秒到点就松手", PetMode.IDLE, e.mode)
        assertFalse(e.isHolding)
    }

    @Test fun aCommandedWalkStillTurnsWhenWanderingIsOff() {
        // 关掉「走动」开关后，命令式走过去（喂食投喂）若需要转身不该被丢掉：
        // MOVE 分支本就是 `!wander && !commanded` 才 idle，说明原意支持 commanded，
        // 而 TURN 分支原先只判 wander（漏项）→ 宠物站在那儿不去吃饭。
        val e = engine()
        e.wander = false
        repeat(40) { e.advance(1.0 / 60) }          // 越过 INTERRUPT_IDLE 闸门
        assertEquals(PetMode.IDLE, e.mode)
        assertTrue("命令它往右走", e.approachStep(e.x + 120.0))
        assertEquals("朝向不同，先转身", PetMode.TURN, e.mode)
        repeat(40) { e.advance(1.0 / 60) }          // 转身 0.5s 结束
        assertEquals("转身后必须真的走起来（修前这里会退回 IDLE）", PetMode.MOVE, e.mode)
        assertTrue("朝向跟着走动方向翻过来", e.facingRight)
        repeat(30) { e.advance(1.0 / 60) }
        assertTrue("一直走到位", e.x > 0.0)
    }

    // ---- dsh109：菜单叠加态 × ATTACHED 互斥（真机 Bug 1/2/3）----------------

    /** 真机 Bug 2：菜单开着点一下宠物本体，不许解吸。根因是 DOWN 里的 `beginDrag()`。 */
    @Test fun pressingAPinnedPetDoesNotDetachIt() {
        val e = engine()
        e.placeAt(-60.0, 300.0)
        e.edgePinned = true
        e.suspendPhysics()

        e.beginDrag()
        assertTrue("手指按下这一下不许清 ATTACHED", e.edgePinned)
        assertTrue("也不许解挂（贴墙就是靠在挂起）", e.physicsSuspended)

        e.cancelDrag()
        assertTrue("点完/取消后仍贴在墙上", e.edgePinned)
        assertTrue(e.physicsSuspended)
    }

    /** 但"确认在拖"必须还能把它从墙上拿下来（2026-10-25 防丢失要求，不许回退）。 */
    @Test fun actuallyDraggingAPinnedPetStillDetachesIt() {
        val e = engine()
        e.placeAt(-60.0, 100.0)
        e.edgePinned = true
        e.suspendPhysics()

        e.beginDrag()
        e.startDragPose()          // 越过 slop，确认是拖拽
        assertFalse("确认拖拽才解吸", e.edgePinned)
        assertFalse("并解挂", e.physicsSuspended)

        e.release(0.0, 0.0)
        repeat(30) { e.advance(1.0 / 60) }
        assertTrue("松手后必须真的往下掉", e.y > 100.0)
    }

    /** 点击是减压互动（原地回应），不是"从墙上跳下来"。 */
    @Test fun tappingAPinnedPetKeepsItHanging() {
        val e = engine()
        e.placeAt(-60.0, 300.0)
        e.edgePinned = true
        e.suspendPhysics()

        e.click()
        assertTrue(e.edgePinned)
        assertTrue(e.physicsSuspended)
        val y = e.y
        repeat(30) { e.advance(1.0 / 60) }
        assertEquals("挂在墙上点一下，y 一像素都不许动", y, e.y, 1e-9)
    }

    /** 真机 Bug 3：菜单一开，墙上那只的**动画**也必须停（旧实现只冻了位置）。 */
    /**
     * dsh237（用户 2026-11-21）：菜单开着**不冻结**宠物，姿态换成「被鼠标拖拽悬空反馈」。
     *
     * 用户原话：「长按桌宠呼出菜单时，桌宠**不冻结**，而是播放"被鼠标拖拽悬空反馈"」。
     * 三条判据：① 姿态换了 ② 动画在走（不是定格）③ **地面上**位置照常受重力/物理支配
     * （空中那颗由 dsh238 的竖直冻结单独管，见 `theMenuPoseHoldsAnAirbornePetInPlace`）。
     */
    @Test fun openingTheMenuSwapsThePoseAndKeepsMoving() {
        val e = engine()
        e.resize(300.0, 600.0)
        e.stopWandering()
        e.placeAt(120.0, 100.0)
        repeat(300) { e.advance(1.0 / 60) }   // 先落到地面：这里验的是"地面上的宠物"
        assertFalse("前提：它站到了地面上", e.airborne)
        e.setMenuPose(ClipSpec("menu_drag", "drag", 24.0, 240))
        assertEquals("姿态必须换成悬空反馈", "menu_drag", e.clip.id)
        assertEquals("仍是待机态（物理照常跑）", PetMode.IDLE, e.mode)

        val frame = e.frameIndex
        repeat(60) { e.advance(1.0 / 60) }
        assertNotEquals("动画必须在走，不许定格", frame, e.frameIndex)
    }

    /** 姿态覆盖是**循环**：一段播完继续播同一段，而不是停在最后一帧（用户否掉的就是定格）。 */
    @Test fun theMenuPoseLoopsInsteadOfStoppingOnTheLastFrame() {
        val e = engine()
        e.resize(300.0, 600.0)
        val pose = ClipSpec("menu_drag", "drag", 10.0, 10) // 1 秒一段，好算
        e.setMenuPose(pose)
        repeat(150) { e.advance(1.0 / 60) } // 2.5 秒 ⇒ 跨过两次片长
        if (e.mode == PetMode.IDLE) {
            assertEquals("待机时永远是那段悬空反馈", "menu_drag", e.clip.id)
            assertTrue("循环播放：index 落在段内，不会卡在最后一帧", e.frameIndex < pose.frames)
        }
    }

    /** 关菜单：姿态还原成普通待机，且**贴墙标记不许被清**（用户死命令）。 */
    @Test fun closingTheMenuRestoresIdleAndKeepsTheWall() {
        val e = engine()
        e.placeAt(-60.0, 300.0)
        e.edgePinned = true
        e.suspendPhysics()
        e.setMenuPose(ClipSpec("menu_drag", "drag", 24.0, 240))

        e.setMenuPose(null)
        assertNull("关菜单后不许还盖着姿态", e.menuPose)
        assertTrue("ATTACHED 不许被菜单周期清掉", e.edgePinned)
        assertTrue("贴墙态仍挂起 = 仍吸在墙上", e.physicsSuspended)
    }

    /** 菜单会话本身不碰物理闸门：非贴墙宠物进菜单后不该被"挂起"。 */
    @Test fun theMenuSessionDoesNotSuspendPhysics() {
        val e = engine()
        e.setMenuPose(ClipSpec("menu_drag", "drag", 24.0, 240))
        assertFalse("菜单不靠 suspendPhysics 定住宠物（那是旧口径）", e.physicsSuspended)
        assertEquals(PetMode.IDLE, e.mode)
    }

    /**
     * dsh238（用户 2026-11-21 报的 bug）：**空中长按呼出菜单，宠物会掉下去**。
     *
     * 形状：手指按下 → `beginDrag()`（DRAG）→ 长按 500ms → 菜单开。
     * 服务侧 `enterMenuSession` 走 `settleAtWall()`，那一行会把 DRAG 转成 IDLE，
     * 于是重力从下一帧接管；而 136 删掉了旧的 `suspendPhysics()`，没人按住它。
     *
     * 修法：`menuPose != null && airborne` 时**只冻竖直**（动画照常循环）。
     * 判据要能证伪：同样的宠物，**没有** menuPose 时必须掉。
     */
    @Test fun theMenuPoseHoldsAnAirbornePetInPlace() {
        val e = engine()
        e.resize(300.0, 600.0)
        e.placeAt(120.0, 100.0)          // 半空
        e.setMenuPose(ClipSpec("menu_drag", "drag", 24.0, 240))
        assertTrue("前提：它确实在半空", e.airborne)

        val y = e.y
        val frame = e.frameIndex
        repeat(120) { e.advance(1.0 / 60) }   // 两秒
        assertEquals("悬空姿态期间竖直位置必须保持", y, e.y, 1e-6)
        assertNotEquals("但动画必须照常循环播（不许定格）", frame, e.frameIndex)
    }

    /** 反向判据：**没有**菜单姿态时，同一只半空宠物必须照常下落（否则上一条是假绿）。 */
    @Test fun anAirbornePetWithoutTheMenuPoseStillFalls() {
        val e = engine()
        e.resize(300.0, 600.0)
        e.placeAt(120.0, 100.0)
        val y = e.y
        repeat(120) { e.advance(1.0 / 60) }
        assertTrue("没有悬空姿态时必须受重力", e.y > y + 1.0)
    }

    /** 关菜单必须**立刻恢复重力** —— 否则它会永远悬在半空（用户要"回到原样"）。 */
    @Test fun closingTheMenuDropsAnAirbornePetAgain() {
        val e = engine()
        e.resize(300.0, 600.0)
        e.placeAt(120.0, 100.0)
        e.setMenuPose(ClipSpec("menu_drag", "drag", 24.0, 240))
        repeat(60) { e.advance(1.0 / 60) }
        val y = e.y

        e.setMenuPose(null)                       // 关菜单
        repeat(60) { e.advance(1.0 / 60) }
        assertTrue("关菜单后必须继续自由落体", e.y > y + 1.0)
    }

    /**
     * 地面上长按菜单**不许**被冻：站着就该站着，冻 y 只会把"跳一下"之类的动作吃掉。
     *
     * 这里只能验"不冻时它确实待在地面"（起跳需要一个没暴露给测试的竖直速度接口），
     * 所以**"只对 airborne 生效"这一条由源码断言钉住**（见 `MenuStateWiringTest`：
     * `settle()` 的冻结分支必须同时含 `menuPose != null`、`airborne`）。
     */
    @Test fun theMenuPoseDoesNotHangAPetStandingOnTheFloor() {
        val e = engine()
        e.resize(300.0, 600.0)
        e.stopWandering()
        e.placeAt(120.0, 100.0)
        repeat(300) { e.advance(1.0 / 60) }   // 先让它落到地面
        assertFalse("前提：它已经站在地面上（不 airborne）", e.airborne)
        val groundY = e.y

        e.setMenuPose(ClipSpec("menu_drag", "drag", 24.0, 240))
        val frame = e.frameIndex
        repeat(60) { e.advance(1.0 / 60) }
        assertNotEquals("动画照常循环", frame, e.frameIndex)
        assertEquals("地面上的菜单姿态不该把它顶起来/悬空", groundY, e.y, 1e-6)
    }

    /** 真机 Bug（dsh110-1）：「吸附态菜单喂食，吃完卡死在喂食动画最后一帧」。 */
    @Test fun aPinnedPoseStillEndsOnTime() {
        val e = engine()
        e.placeAt(-60.0, 300.0)
        e.edgePinned = true
        e.suspendPhysics()

        assertTrue(e.holdPose("idle", 0.5, "idle"))
        repeat(40) { e.advance(1.0 / 60) }   // 0.66 秒
        assertEquals("贴墙姿势到点必须回待机，否则就是卡最后一帧", PetMode.IDLE, e.mode)
        assertTrue("回待机之后仍贴在墙上", e.edgePinned)
        assertTrue(e.physicsSuspended)
    }

    /** 看门狗用的最高优先级复位：能穿透菜单姿态 + 姿势 + 生气，但绝不把墙上的放下来。 */
    @Test fun forceIdleBreaksEveryFreezeAndKeepsTheWall() {
        val e = engine()
        e.placeAt(-60.0, 300.0)
        e.edgePinned = true
        e.setMenuPose(ClipSpec("menu_drag", "drag", 24.0, 240))
        assertTrue(e.holdPose("idle", 10.0, "idle"))

        e.forceIdle()
        assertNull("菜单姿态覆盖必须被解除", e.menuPose)
        assertEquals(PetMode.IDLE, e.mode)
        assertFalse(e.isHolding)
        assertTrue("贴墙标记不许被复位清掉", e.edgePinned)
        assertTrue("复位后仍挂在墙上（挂起）", e.physicsSuspended)
    }

    /** 非贴墙态的 forceIdle 要把物理恢复，别变成"一按看门狗就永久冻结"。 */
    @Test fun forceIdleResumesPhysicsForAFreePet() {
        val e = engine()
        e.setMenuPose(ClipSpec("menu_drag", "drag", 24.0, 240))
        e.forceIdle()
        assertFalse(e.physicsSuspended)
        assertEquals(PetMode.IDLE, e.mode)
    }

    /**
     * dsh233 真机 bug 回归：热替换形象后，**新形象独有**的动作必须能通过 `playClip(id)` 播。
     *
     * 走的是 `applySkin → engine.reloadClips(新 clips)` 这条路（把动作包并进内置形象就靠它）。
     * 旧实现 `allClips` 是 `val`，`reloadClips` 只换 `groups` ⇒ 渲染正常、但
     * `playClip("素材包独有 id")` 一律返回拒绝，真机表现是**长按菜单点动作没反应**
     * （日志 `menu action.play: clip refused: …`）。
     */
    @Test fun playClipFindsActionsThatArrivedThroughReloadClips() {
        val e = engine()
        assertEquals("换之前当然找不到", PlayResult.UNKNOWN_CLIP, e.playClip("shenshen#animx2frandomx2fx4e0b"))
        e.reloadClips(
            clips + ClipSpec("shenshen#animx2frandomx2fx4e0b", "random", 24.0, 24),
        )
        assertEquals("热替换进来的动作必须能播", PlayResult.OK, e.playClip("shenshen#animx2frandomx2fx4e0b"))
        assertEquals(PetMode.CLICK, e.mode)
    }

    /**
     * dsh236：`playClip` 必须**分开报原因**（用户 2026-11-21 的"点了没反应"排查结论）。
     *
     * 旧实现把"暂停中 / 正在拖 / id 不存在"三种情况都返回 false，调用方只能沉默，
     * 于是用户看到的就是"点了没反应"，而日志里也查不出是哪一种。
     */
    @Test fun playClipExplainsWhyItRefused() {
        val e = engine()
        e.paused = true
        assertEquals("暂停中", PlayResult.PAUSED, e.playClip("idle"))
        e.paused = false
        e.enterModeForTest(PetMode.DRAG)
        assertEquals("正在拖", PlayResult.DRAGGING, e.playClip("idle"))
        e.enterModeForTest(PetMode.THROWN)
        assertEquals("飞行中", PlayResult.THROWN, e.playClip("idle"))
        e.enterModeForTest(PetMode.IDLE)
        assertEquals("id 不存在", PlayResult.UNKNOWN_CLIP, e.playClip("no_such_clip"))
        assertEquals("都对了才播", PlayResult.OK, e.playClip("idle"))
    }

    /** 进菜单会话要清动量：`settleAtWall` 之后不许还带着抛掷速度（否则关菜单就"顺着方向滑"）。 */
    @Test fun settleAtWallDropsLeftoverVelocity() {
        val e = engine()
        e.enterModeForTest(PetMode.DRAG)
        e.release(900.0, -200.0)
        assertNotEquals("前置：确实有速度", 0.0, e.vx, 0.0)
        e.settleAtWall(e.x)
        assertEquals("进菜单要清 vx", 0.0, e.vx, 0.0)
        assertEquals("进菜单要清 vy", 0.0, e.vy, 0.0)
    }
}
