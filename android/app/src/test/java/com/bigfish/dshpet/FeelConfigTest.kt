package com.bigfish.dshpet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 220锛氱敥鍑烘。浣?+ Q 寮瑰嚑浣曠殑閰嶇疆鍖栬涓猴紙绾?JVM锛夈€?*/
class FeelConfigTest {

    @Test
    fun throwStrengthCapsMatchDesktop() {
        assertEquals(3600.0, ThrowStrength.GENTLE.cap, 0.0)
        assertEquals(4800.0, ThrowStrength.STANDARD.cap, 0.0)
        assertEquals(7200.0, ThrowStrength.STRONG.cap, 0.0)
        assertEquals(9000.0, ThrowStrength.CRAZY.cap, 0.0)
        assertEquals(ThrowStrength.STANDARD, ThrowStrength.fromKey(null))
        assertEquals(ThrowStrength.CRAZY, ThrowStrength.fromKey(" CRAZY "))
    }

    @Test
    fun defaultSquashGeometryIsUnchanged() {
        val old = Squash.geometry(0f, 0f, 100f, 200f, .5)
        val configured = FloatArray(4)
        Squash.writeGeometry(0f, 0f, 100f, 200f, .5, bounces = 1, strength = 1f, out = configured)
        assertTrue(old.contentEquals(configured))
        // sin(蟺/2)=1 鈬?+10% 瀹姐€佲垝15% 楂?        assertEquals(110f, configured[2], .01f)
        assertEquals(170f, configured[3], .01f)
        assertEquals(-5f, configured[0], .01f)
        assertEquals(30f, configured[1], .01f)
    }

    @Test
    fun bouncesAndStrengthAreApplied() {
        val two = FloatArray(4)
        // bounces=2, progress=.25 鈬?abs(sin(蟺路.5))=1
        Squash.writeGeometry(0f, 0f, 100f, 200f, .25, bounces = 2, strength = 1f, out = two)
        assertEquals(110f, two[2], .01f)
        assertEquals(170f, two[3], .01f)

        val half = FloatArray(4)
        Squash.writeGeometry(0f, 0f, 100f, 200f, .5, bounces = 1, strength = .5f, out = half)
        assertEquals(105f, half[2], .01f)
        assertEquals(185f, half[3], .01f)
    }

    @Test
    fun visualClockEndsNonMoveClipsAtTheVisualTime() {
        fun engine(speed: Double): PetEngine {
            val e = PetEngine(
                listOf(ClipSpec(id = "idle", group = "idle", fps = 10.0, frames = 10)),
            )
            e.ambientScheduler = true
            e.playbackSpeed = speed
            repeat(11) { e.advance(.05) }
            return e
        }
        assertTrue("2x 应在 .55s 前结束一帧 1s 的 idle", engine(2.0).consumeIdleCycleEnd())
        assertTrue("1x 在 .55s 时还不应结束", !engine(1.0).consumeIdleCycleEnd())
    }

    @Test
    fun playbackSpeedIsClampedToTheSixSupportedSteps() {
        assertEquals(2f, PetOptions(playbackSpeed = 3f).normalized().playbackSpeed, 0.001f)
        assertEquals(2f, PetOptions(playbackSpeed = 4f).normalized().playbackSpeed, 0.001f)
        assertEquals(0.5f, PetOptions(playbackSpeed = 0.1f).normalized().playbackSpeed, 0.001f)
    }

    @Test
    fun moveIgnoresPlaybackSpeedEntirely() {
        fun move(speed: Double): PetEngine {
            val e = PetEngine(
                listOf(ClipSpec(id = "idle", group = "idle", fps = 10.0, frames = 100)),
            )
            e.enterModeForTest(PetMode.MOVE)
            e.playbackSpeed = speed
            e.advance(.05)
            return e
        }
        // 222：MOVE 恒 1x，2x 不应让帧钟多走（否则循环重解码 + 脚打滑）。
        assertEquals(move(1.0).frameIndex, move(2.0).frameIndex)
    }

    @Test
    fun playbackSpeedOnlyAdvancesTheFrameClock() {
        fun engine(speed: Double): PetEngine {
            val e = PetEngine(
                listOf(ClipSpec(id = "idle", group = "idle", fps = 10.0, frames = 100)),
            )
            e.playbackSpeed = speed
            e.advance(.25)
            return e
        }
        val normal = engine(1.0).frameIndex
        val fast = engine(2.0).frameIndex
        assertTrue("2x 必须让帧号走得更快：normal=$normal fast=$fast", fast > normal)
    }
}

