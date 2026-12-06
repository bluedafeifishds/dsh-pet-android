package com.bigfish.dshpet.assets.pipeline

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 路径的唯一来源。
 *
 * 这些用例保护的是**安全边界**：一旦 `isSafeRelative` 放宽，ZIP 导入的
 * "路径穿越"防线就没了，一个 `../../shared_prefs/x.xml` 就能写到应用配置目录。
 * 所以每条拒绝都要有对应用例，且用消息写明"为什么必须拒绝"。
 */
class AssetLayoutTest {

    private val filesDir = File("/data/user/0/com.bigfish.dshpet/files")

    @Test
    fun `safe relative paths are accepted`() {
        assertTrue("普通相对路径", AssetLayout.isSafeRelative("anim/idle/待机呼吸休闲"))
        assertTrue("中文与下划线", AssetLayout.isSafeRelative("a_b/c-d/f_0001.webp"))
        assertTrue("单段", AssetLayout.isSafeRelative("manifest.json"))
        assertTrue("点开头的隐藏文件不是穿越", AssetLayout.isSafeRelative(".hidden"))
        // 回归用例：内容寻址的文件名是 64 hex + "." + ext = 69 字符，
        // 曾被「单段 ≤64」误判成非法路径（单测抓到过一次）
        assertTrue(
            "sha256 文件名必须合法",
            AssetLayout.isSafeRelative("assets/aa/${"a".repeat(64)}.webp"),
        )
    }

    @Test
    fun `traversal and absolute paths are rejected`() {
        assertFalse("上跳", AssetLayout.isSafeRelative("../shared_prefs/x.xml"))
        assertFalse("夹在中间的上跳", AssetLayout.isSafeRelative("anim/../../x"))
        assertFalse("绝对路径", AssetLayout.isSafeRelative("/data/local/tmp/x"))
        assertFalse("Windows 盘符", AssetLayout.isSafeRelative("C:/x"))
        assertFalse("反斜杠", AssetLayout.isSafeRelative("anim\\idle"))
        assertFalse("当前目录段", AssetLayout.isSafeRelative("./x"))
        assertFalse("空段", AssetLayout.isSafeRelative("a//b"))
        assertFalse("空串", AssetLayout.isSafeRelative(""))
    }

    @Test
    fun `control characters and overlong paths are rejected`() {
        assertFalse("换行注入", AssetLayout.isSafeRelative("a\nb"))
        assertFalse("NUL", AssetLayout.isSafeRelative("a\u0000b"))
        assertFalse("超长", AssetLayout.isSafeRelative("a/".repeat(120) + "x"))
    }

    @Test
    fun `frame names are zero padded from 1`() {
        assertEquals("f_0001.webp", AssetLayout.frameName(1))
        assertEquals("f_0060.webp", AssetLayout.frameName(60))
        assertEquals("f_0241.webp", AssetLayout.frameName(241))
        try {
            AssetLayout.frameName(0)
            throw AssertionError("0 必须是非法下标（帧从 1 开始）")
        } catch (_: IllegalArgumentException) {
            // 期望
        }
    }

    @Test
    fun `clip dirs reject unsafe input`() {
        val root = AssetLayout.characterRoot(filesDir, "shenshen")
        assertEquals(
            File(root, "anim/idle/待机呼吸休闲"),
            AssetLayout.clipDir(root, "anim/idle/待机呼吸休闲"),
        )
        try {
            AssetLayout.clipDir(root, "../escape")
            throw AssertionError("不安全的 clip 目录必须抛")
        } catch (_: IllegalArgumentException) {
            // 期望
        }
    }

    @Test
    fun `layout roots are consistent`() {
        assertEquals(File(filesDir, "characters/shenshen"), AssetLayout.characterRoot(filesDir, "shenshen"))
        assertEquals(
            File(filesDir, "characters/.staging/shenshen"),
            AssetLayout.characterStaging(filesDir, "shenshen"),
        )
    }

    @Test
    fun `extension whitelist only allows webp png json`() {
        assertTrue(AssetLayout.hasAllowedExtension("f_0001.webp"))
        assertTrue(AssetLayout.hasAllowedExtension("x.PNG"))
        assertTrue(AssetLayout.hasAllowedExtension("manifest.json"))
        assertFalse("可执行文件必须拒绝", AssetLayout.hasAllowedExtension("x.apk"))
        assertFalse("dex 必须拒绝", AssetLayout.hasAllowedExtension("classes.dex"))
        assertFalse("无扩展名", AssetLayout.hasAllowedExtension("noext"))
        assertEquals("webp", AssetLayout.extensionOf("A.WEBP"))
        assertEquals("", AssetLayout.extensionOf("trailingdot."))
    }
}
