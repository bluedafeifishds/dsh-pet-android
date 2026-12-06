package com.bigfish.dshpet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P4 真机问题（2026-10-25 用户报的 7 条）里能被 JVM 钉死的那几条的回归契约。
 *
 * 剩下的（窗口负坐标是否被系统贴回、小窗坐标系、开机广播）只能在真机上看 dump，
 * 这里是「引擎侧不许再退回去」的那一半。
 */
class P4RegressionTest {

    private val clips = listOf(
        ClipSpec("idle", "idle", 24.0, 24),
        ClipSpec("drag", "drag", 24.0, 24),
        ClipSpec("walk", "move", 24.0, 24, stride = 120.0),
    )

    private fun engine() = PetEngine(clips, random = kotlin.random.Random(7)).apply {
        resize(300.0, 600.0)
        restorePosition(.5, .5)
    }

    /**
     * 问题 5：空中长按呼出菜单时，宠物必须**当帧**定住。
     *
     * 修前：长按回调里先 cancelDrag()（→idle），重力立刻接管，菜单刚开宠物就往下掉。
     * 修后：`showActions` 调 `suspendPhysics()`，settle 走 holdStill，y 一帧都不许变。
     */
    @Test
    fun `a suspended pet in mid air does not fall a single frame`() {
        val e = engine()
        e.placeAt(120.0, 120.0)          // 悬在半空
        assertTrue(e.airborne)
        e.suspendPhysics()
        val before = e.y
        repeat(40) { e.advance(.05) }
        assertEquals(before, e.y, 1e-9)
    }

    /**
     * 用户 2026-10-25 的**顶部物理死锁**：被往上甩之后贴在状态栏下方不下来。
     *
     * 根因是只 `clampY` 夹坐标、不清向上的 vy：每帧继续向上→再被夹→再保留，
     * 永久钉在顶边。修后撞顶当帧清掉向上的分量，重力立刻接管往下掉。
     */
    @Test
    fun `a pet thrown at the ceiling comes back down`() {
        val e = engine()
        e.setTopLimit(100.0)
        e.placeAt(150.0, 300.0)
        e.beginDrag()
        e.release(0.0, -4000.0)          // 猛往上甩
        repeat(180) { e.advance(.016) }  // ≈2.9 秒
        assertTrue("pet stuck at y=${e.y}", e.y > 105.0)
    }

    /** 从灵动岛放出来必须当场获得向下速度，不能停在顶边等重力「慢慢启动」。 */
    @Test
    fun `releasing from the island pushes the pet downwards immediately`() {
        val e = engine()
        e.setTopLimit(100.0)
        e.placeAt(150.0, 100.0)
        e.suspendPhysics()
        e.releaseFromTop()
        assertTrue(e.vy > 0.0)
        assertTrue(!e.physicsSuspended)
        repeat(30) { e.advance(.016) }
        assertTrue("pet did not drop from y=${e.y}", e.y > 100.0)
    }

    /** 问题 1：吸附落定必须清掉抛掷动量，否则下一帧积分立刻把它带走。 */
    @Test
    fun `settling at a wall drops the throw momentum`() {
        val e = engine()
        e.beginDrag()
        e.release(-900.0, 0.0)
        assertTrue(e.isMoving)
        e.settleAtWall(0.0)
        assertEquals(0.0, e.vx, 1e-9)
        assertEquals(0.0, e.vy, 1e-9)
        assertEquals(0.0, e.x, 1e-9)
    }

    /** 半沉浸：开了越界后 placeAt 允许负坐标，关掉（默认 0）则夹回 0。 */
    @Test
    fun `overhang lets the body park half off screen`() {
        val e = engine()
        e.edgeOverhang = 108.0
        e.placeAt(-108.0, 300.0)
        assertEquals(-108.0, e.x, 1e-9)

        val plain = engine()
        plain.placeAt(-108.0, 300.0)
        assertEquals(0.0, plain.x, 1e-9)
    }

    /**
     * 贴墙休息期间不许被游走模块领走（用户实测：吸上后几秒自己走回屏幕中间）。
     *
     * 判据是 `advance` 之后 x 不变——MOVE 分支每次都会按插值改 x，冻结必须挡在它前面。
     */
    @Test
    fun `a pinned pet does not wander away from the wall`() {
        val e = engine()
        e.edgeOverhang = 108.0
        e.placeAt(-108.0, 300.0)
        e.edgePinned = true
        e.suspendPhysics()
        repeat(60) { e.advance(.05) }
        assertEquals(-108.0, e.x, 1e-9)
    }

    /**
     * 死规②（项目三期第 2 条）：吸附态下 X 轴必须锁死为吸附边缘常量。
     *
     * 「如果因为点击触发了动作或表情，强制剥离该动画的根节点位移，仅允许原地播放，
     * 绝不能因为动画形变导致桌宠脱离贴边位置。」
     *
     * 这里直接模拟"别的代码把根节点挪走"，断言下一帧被拉回锚点——
     * 因为可信的不是"我们不做位移"，而是"即便做了也会被纠正"。
     */
    @Test
    fun `pinned pet x is restored after an external position change`() {
        val e = engine()
        e.edgeOverhang = 108.0
        e.placeAt(-108.0, 300.0)
        e.edgePinned = true
        e.suspendPhysics()
        // 模拟点击动画/模块把根节点挪离墙边
        e.placeAt(-40.0, 300.0)
        e.advance(.05)
        assertEquals("吸附态每帧强制回拉锚点", -108.0, e.x, 1e-9)
    }

    /**
     * 死规①（项目三期第 2 条）：边缘吸附期间碰撞事件对情绪引擎静默。
     *
     * 现在碰巧没有"碰撞→生气"的路径（`anger()` 只被喂食和闲置调用），
     * 但这条守卫保证**将来接上碰撞也不会违反死规**。
     */
    @Test
    fun `collision anger is silenced while pinned to the wall`() {
        val e = engine()
        e.placeAt(100.0, 300.0)
        e.edgePinned = true
        assertFalse("吸附期间碰撞不许触发生气", e.anger(1.0, fromCollision = true))
        assertFalse("edgePinned 之后 angerLeft 必须仍是 0", e.isAngry)
    }

    /**
     * 拖动必须解除贴墙（否则「半个身子在屏外」的宠物拖不动 = 找不回来）。
     *
     * dsh109 改了口径：**按下这一下不解吸**（真机 Bug 1/2：长按唤菜单的 DOWN 就把标记清了，
     * 菜单一关宠物从墙上掉下来；菜单开着点一下也被解吸）。解吸推迟到 `startDragPose()`
     * —— 也就是手指真的越过 slop、确认是在拖的时候。防丢失能力一点没少。
     */
    @Test
    fun `a real drag releases the wall pin and the physics hold`() {
        val e = engine()
        e.edgeOverhang = 108.0
        e.placeAt(-108.0, 300.0)
        e.edgePinned = true
        e.suspendPhysics()

        e.beginDrag()
        assertEquals("按下只是按住，不许解吸", true, e.edgePinned)
        assertEquals("也不许解挂", true, e.physicsSuspended)

        e.startDragPose()   // 越过 slop：确认拖拽
        assertEquals(false, e.edgePinned)
        assertEquals(false, e.physicsSuspended)
        e.dragTo(40.0, 300.0)
        assertEquals(40.0, e.x, 1e-9)
    }
}