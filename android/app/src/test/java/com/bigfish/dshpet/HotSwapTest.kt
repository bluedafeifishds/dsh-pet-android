package com.bigfish.dshpet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 热切换的两个纯逻辑面（用户 2026-11-01 第 2/3 条）：
 * 1. 形象包的帧路径走"安装时枚举出的真实文件名"，不再拼 `f_0001.webp`；
 * 2. [PetEngine.reloadClips] 换动画组时**位置/朝向一个都不许动**（原地变身）。
 */
class HotSwapTest {

    private fun clip(
        id: String,
        group: String,
        frames: Int = 12,
        fps: Double = 24.0,
        files: List<String> = emptyList(),
        path: String = "clips/${group}_0123456789ab",
    ) = ClipSpec(id, group, fps, frames, path = path, files = files)

    /** 五个必需组齐活的最小形象。 */
    private fun builtinClips(): List<ClipSpec> = listOf(
        clip("idle-1", "idle"),
        clip("move-1", "move"),
        clip("turn-1", "turn"),
        clip("click-1", "click"),
        clip("drag-1", "drag"),
    )

    @Test
    fun skinClipUsesTheEnumeratedFileName() {
        val skin = clip(
            "self.baie.q#idle", "idle", frames = 3,
            files = listOf("frames/idle/0001.webp", "frames/idle/0002.webp", "frames/idle/0003.webp"),
            path = "",
        )
        assertEquals("frames/idle/0001.webp", skin.framePath(0))
        assertEquals("frames/idle/0003.webp", skin.framePath(2))
        assertEquals("越界必须夹住，不能返回不存在的帧", "frames/idle/0003.webp", skin.framePath(99))
    }

    @Test
    fun builtinClipKeepsTheOldPathRule() {
        val builtin = clip("idle-1", "idle", frames = 5)
        assertEquals("pet/clips/idle_0123456789ab/f_0001.webp", builtin.framePath(0))
        assertEquals("pet/clips/idle_0123456789ab/f_0005.webp", builtin.framePath(4))
        assertEquals("负数索引夹到第 1 帧", "pet/clips/idle_0123456789ab/f_0001.webp", builtin.framePath(-3))
    }

    @Test
    fun reloadKeepsPositionAndMode() {
        val engine = PetEngine(builtinClips())
        // 必须先给世界尺寸，否则 clampX/clampY 会把 0 当右边界、placeAt 直接夹成 0。
        engine.resize(800.0, 1600.0, SourceBox(0.0, 0.0, 300.0, 400.0))
        engine.placeAt(321.0, 654.0)
        val modeBefore = engine.mode
        engine.reloadClips(
            listOf(
                clip("skin#idle", "idle", frames = 40),
                clip("skin#move", "move", frames = 40),
                clip("skin#turn", "turn", frames = 40),
                clip("skin#click", "click", frames = 40),
                clip("skin#drag", "drag", frames = 40),
            ),
        )
        assertEquals(321.0, engine.x, 0.0001)
        assertEquals(654.0, engine.y, 0.0001)
        assertEquals("模式不许被换形象改掉", modeBefore, engine.mode)
        assertEquals("skin#idle", engine.clip.id)
        assertEquals(40, engine.clip.frames)
    }

    @Test
    fun reloadFallsBackToIdleWhenTheNewSkinLacksTheCurrentGroup() {
        val engine = PetEngine(builtinClips())
        // 让引擎当前停在 click（包里有 daze → 切过来后没有 click 组）
        engine.click()
        assertEquals("click", engine.clip.group)
        engine.reloadClips(
            listOf(
                clip("skin#idle", "idle", frames = 10),
                clip("skin#move", "move", frames = 10),
                clip("skin#turn", "turn", frames = 10),
                clip("skin#drag", "drag", frames = 10),
            ),
        )
        assertEquals("没有 click 组就该退回 idle，而不是留着一段已不存在的动画", "idle", engine.clip.group)
    }

    @Test
    fun reloadWithoutIdleIsRejected() {
        val engine = PetEngine(builtinClips())
        assertThrows(IllegalStateException::class.java) {
            engine.reloadClips(listOf(clip("skin#move", "move")))
        }
        assertEquals("失败后旧形象必须还在（调用方据此回滚）", "idle", engine.clip.group)
    }
}
