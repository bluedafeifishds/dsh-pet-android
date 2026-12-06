package com.bigfish.dshpet.reset

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 234：勾选 key -> target 的映射与 settings 边界。 */
class ResetSelectionTest {

    private fun temp(): File = Files.createTempDirectory("reset-selection").toFile().apply {
        File(this, "settings").mkdirs()
        File(this, "characters/shenshen").mkdirs()
        File(this, "characters/third").mkdirs()
        File(this, "config/__builtin__").mkdirs()
        File(this, "config/third").mkdirs()
        File(this, "images").mkdirs()
        File(this, "audio").mkdirs()
        // dsh339：清单会过滤「0 字节且计数 0」的行（空目录不再以 0 B 出现），所以夹具要给
        // 每一项放 1 字节 —— 否则 selectableKeys 为空，`selection(dir, 空集)` 直接返回 null，
        // 全选路径没法测。真实设备上这些目录不会真是空的。
        listOf(
            "settings/pet.json",
            "characters/shenshen/a.bin",
            "characters/third/b.bin",
            "config/__builtin__/c.json",
            "config/third/d.json",
            "images/i.bin",
            "audio/a.bin",
        ).forEach { File(this, it).writeBytes(ByteArray(1)) }
    }

    @Test
    fun settingsAloneIsRejected() {
        val dir = temp()
        assertNull("settings 只能跟全选走", ResetPlan.selection(dir, setOf("settings")))
    }

    @Test
    fun charactersDeletesThirdPartyAndItsConfigButKeepsActionPack() {
        val dir = temp()
        val selection = ResetPlan.selection(dir, setOf("characters"))!!
        val paths = selection.targets.map { it.file.relativeTo(dir).path.replace('\\', '/') }
        assertTrue(paths.contains("characters/third"))
        assertTrue("形象配置必须连坐", paths.contains("config/third"))
        assertFalse("shenshen 归 action_pack，不许被 characters 带走", paths.contains("characters/shenshen"))
        assertFalse(paths.contains("config/__builtin__"))
    }

    @Test
    fun fullSelectionUsesTheOriginalTargetList() {
        val dir = temp()
        val all = ResetPlan.selectableKeys(dir)
        val selection = ResetPlan.selection(dir, all)!!
        assertTrue(selection.full)
        assertEquals(ResetPlan.targets(dir).size, selection.targets.size)
    }
}
