package com.bigfish.dshpet.config

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 删形象后配置的去留（dsh253，用户 2026-11-28 原话要求"保留"和"一起删"都能做）。
 *
 * 默认 KEEP 是安全的一侧（更新形象不丢配置）；DELETE 只由确认框里"同时清理"勾选触发。
 */
class SkinConfigRetentionTest {

    private lateinit var root: File

    @Before
    fun setUp() {
        root = Files.createTempDirectory("retention").toFile()
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun makeConfig(id: String): File =
        ConfigPaths.dirFor(root, id).also {
            it.mkdirs()
            File(it, "PhrasePool.json").writeText("{}")
            File(it, "actions.json").writeText("{}")
        }

    @Test
    fun keepLeavesTheConfigInPlace() {
        val dir = makeConfig("self.baie.q")

        val deleted = SkinConfigRetention.afterSkinRemoved(
            root, "self.baie.q", SkinConfigRetention.Retention.KEEP,
        )

        assertFalse("保留不删任何东西", deleted)
        assertTrue("台词配置还在", File(dir, "PhrasePool.json").isFile)
        assertTrue("动作配置还在", File(dir, "actions.json").isFile)
    }

    @Test
    fun deleteRemovesOnlyThatSkinsConfig() {
        val mine = makeConfig("self.baie.q")
        val other = makeConfig("shenshen")
        // 素材目录必须一根汗毛都不动
        val material = File(root, "characters/self.baie.q").also {
            it.mkdirs()
            File(it, "manifest.json").writeText("{}")
        }

        val deleted = SkinConfigRetention.afterSkinRemoved(
            root, "self.baie.q", SkinConfigRetention.Retention.DELETE,
        )

        assertTrue("配置目录被清掉", deleted)
        assertFalse("自己的配置不该留下", mine.exists())
        assertTrue("别人的配置不许被连坐", File(other, "PhrasePool.json").isFile)
        assertTrue("素材目录不属于本函数管", File(material, "manifest.json").isFile)
    }

    @Test
    fun builtinIsNeverTouchedAndMissingDirsAreIdempotent() {
        assertFalse(
            "内置形象没有删除这回事，传 null 一律不动",
            SkinConfigRetention.afterSkinRemoved(root, null, SkinConfigRetention.Retention.DELETE),
        )
        assertFalse(
            "删一个没有配置的形象不该报错/返回 true",
            SkinConfigRetention.afterSkinRemoved(root, "never.installed", SkinConfigRetention.Retention.DELETE),
        )
    }
}
