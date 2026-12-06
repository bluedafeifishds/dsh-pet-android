package com.bigfish.dshpet.skin

import com.bigfish.dshpet.assets.pipeline.AssetLayout
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * P3.2 第 3 步：安装层。
 *
 * 重点不是"能装上"，而是**四个防覆盖分支**与**原子替换的失败面**：
 * 装上之后旧版本还在不在、登记表有没有被写脏、坏包会不会留下半截目录。
 */
class SkinInstallerTest {

    private lateinit var filesDir: File
    private lateinit var workDir: File

    @Before
    fun setUp() {
        filesDir = Files.createTempDirectory("skinfiles").toFile()
        workDir = Files.createTempDirectory("skinzip").toFile()
    }

    @After
    fun tearDown() {
        filesDir.deleteRecursively()
        workDir.deleteRecursively()
    }

    // ---- 造包 ---------------------------------------------------------------

    private val webpBytes: ByteArray = "RIFF".toByteArray() + ByteArray(4) { 0x24 } +
        "WEBPVP8L".toByteArray() + ByteArray(10) { 0x11 }

    private fun manifest(
        id: String = "self.test.skin",
        version: String = "1.0.0",
        name: String = "测试形象",
        body: String = "[10, 20, 110, 220]",
        head: String = "[30, 20, 90, 80]",
        extra: String = "",
    ): String = """{"id":"$id","name":"$name","version":"$version","type":"skin","kind":"content",""" +
        """"api_version":"1","body_box":$body,"head_box":$head,"canvas":[240,320]""" +
        (if (extra.isEmpty()) "" else ",$extra") + "}"

    private fun zip(
        name: String = "pack-${System.nanoTime()}.zip",
        manifestText: String = manifest(),
        extraTop: Pair<String, ByteArray>? = null,
        vararg entries: Pair<String, ByteArray>,
    ): File {
        val file = File(workDir, name)
        ZipOutputStream(file.outputStream()).use { out ->
            out.putNextEntry(ZipEntry("manifest.json"))
            out.write(manifestText.toByteArray(Charsets.UTF_8))
            out.closeEntry()
            extraTop?.let { (entryName, bytes) ->
                out.putNextEntry(ZipEntry(entryName))
                out.write(bytes)
                out.closeEntry()
            }
            for ((entryName, bytes) in entries) {
                out.putNextEntry(ZipEntry(entryName))
                out.write(bytes)
                out.closeEntry()
            }
        }
        return file
    }

    private fun goodPack(
        version: String = "1.0.0",
        frameBytes: ByteArray = webpBytes,
        name: String = "pack-${System.nanoTime()}.zip",
    ): File = zip(
        name = name,
        manifestText = manifest(version = version),
        entries = arrayOf("frames/idle/f_0001.webp" to frameBytes),
    )

    private fun installer(registry: SkinRegistry = SkinRegistry(filesDir).also { it.load() }) =
        SkinInstaller(filesDir, registry)

    private fun errorOf(result: SkinInstaller.Result): SkinError {
        assertTrue("期望 Fail，实际 $result", result is SkinInstaller.Result.Fail)
        return (result as SkinInstaller.Result.Fail).issue.error
    }

    private fun installedDir(id: String = "self.test.skin") = AssetLayout.characterRoot(filesDir, id)

    // ---- 全新安装 -------------------------------------------------------------

    @Test
    fun aFreshInstallLandsTheFilesAndRegistersTheSkin() {
        val registry = SkinRegistry(filesDir).also { it.load() }
        val result = installer(registry).install(goodPack())

        assertTrue("$result", result is SkinInstaller.Result.Done)
        val done = result as SkinInstaller.Result.Done
        assertEquals(SkinInstaller.Kind.FRESH, done.plan.kind)
        assertNull(done.replaced)
        assertTrue("新装默认启用", done.entry.enabled)

        val dir = installedDir()
        assertTrue(dir.isDirectory)
        assertTrue(File(dir, "frames/idle/f_0001.webp").isFile)

        // 我们重写的那份 manifest 必须带推导值与安装元信息。
        val written = File(dir, "manifest.json").readText(Charsets.UTF_8)
        assertTrue(written, written.contains("\"baseWidth\":100"))
        assertTrue(written, written.contains("\"originY\":220"))
        assertTrue(written, written.contains("\"integrity\""))

        val state = registry.current()
        assertEquals(1, state.entries.size)
        assertEquals("1.0.0", state.entries[0].version)
        assertEquals(1, state.entries[0].fileCount)
        // 装上不等于用上：active 仍是内置。
        assertNull(state.activeId)
    }

    @Test
    fun aBadPackWithVoiceFilesIsRejectedAndLeavesNoDirectory() {
        val pack = zip(
            manifestText = manifest(),
            entries = arrayOf(
                "frames/idle/f_0001.webp" to webpBytes,
                "audio/vo_1.ogg" to ByteArray(16),
            ),
        )
        val result = installer().install(pack)
        assertEquals(SkinError.ENTRY_EXTENSION, errorOf(result))
        assertFalse("被拒的包不许落盘", installedDir().exists())
    }

    @Test
    fun aPackWithoutBodyBoxIsRejected() {
        val pack = zip(
            manifestText = """{"id":"self.test.skin","version":"1.0.0","head_box":[1,2,3,4]}""",
            entries = arrayOf("frames/idle/f_0001.webp" to webpBytes),
        )
        assertEquals(SkinError.BOX_MISSING, errorOf(installer().install(pack)))
        assertFalse(installedDir().exists())
    }

    @Test
    fun aFrameWhoseBytesAreNotWebpHiddenBehindTheExtensionIsRejected() {
        // 扩展名合法、文件头是 apk 的 PK 头：必须在落盘期被 magic 拦下。
        val fake = byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 3, 4) + ByteArray(32)
        val result = installer().install(goodPack(frameBytes = fake))
        assertEquals(SkinError.ENTRY_MAGIC, errorOf(result))
        assertFalse("半截目录必须清干净", installedDir().exists())
    }

    // ---- 防覆盖四分支 ----------------------------------------------------------

    @Test
    fun reinstallingTheExactSamePackIsRefused() {
        val installer = installer()
        val pack = goodPack()
        assertTrue(installer.install(pack) is SkinInstaller.Result.Done)

        // 同一个文件再装一次：版本相同、指纹相同 → 拒绝。
        val again = installer.install(pack)
        assertEquals(SkinError.ALREADY_EXISTS, errorOf(again))
        val message = (again as SkinInstaller.Result.Fail).issue.message
        assertTrue(message, message.contains("已经装过"))
        assertTrue("旧版本必须还在", installedDir().isDirectory)
    }

    @Test
    fun theSameVersionWithDifferentContentIsRefusedAndTellsTheUserToBumpTheVersion() {
        val installer = installer()
        assertTrue(installer.install(goodPack()) is SkinInstaller.Result.Done)

        val tweaked = goodPack(frameBytes = webpBytes + ByteArray(4) { 0x22 })
        val result = installer.install(tweaked)
        assertEquals(SkinError.ALREADY_EXISTS, errorOf(result))
        val message = (result as SkinInstaller.Result.Fail).issue.message
        assertTrue(message, message.contains("版本号"))
    }

    @Test
    fun anUpgradeNeedsConfirmationAndThenReplacesTheFiles() {
        val registry = SkinRegistry(filesDir).also { it.load() }
        val installer = installer(registry)
        assertTrue(installer.install(goodPack(version = "1.0.0")) is SkinInstaller.Result.Done)

        val upgrade = goodPack(version = "1.1.0", frameBytes = webpBytes + ByteArray(8) { 0x33 })
        val needConfirm = installer.install(upgrade)
        assertTrue("升级必须先确认", needConfirm is SkinInstaller.Result.NeedConfirm)
        val plan = (needConfirm as SkinInstaller.Result.NeedConfirm).plan
        assertEquals(SkinInstaller.Kind.UPGRADE, plan.kind)
        assertEquals(SkinError.CONFIRM_UPDATE, plan.confirm?.error)
        assertEquals("1.0.0", registry.current().entries[0].version)

        val done = installer.install(upgrade, acceptUpgrade = true)
        assertTrue("$done", done is SkinInstaller.Result.Done)
        assertEquals("1.1.0", registry.current().entries[0].version)
        assertEquals(webpBytes.size + 8L, registry.current().entries[0].bytes)
    }

    @Test
    fun aDowngradeIsOfferedButDefaultsToCancel() {
        val registry = SkinRegistry(filesDir).also { it.load() }
        val installer = installer(registry)
        assertTrue(installer.install(goodPack(version = "1.1.0")) is SkinInstaller.Result.Done)

        val downgrade = goodPack(version = "1.0.0", frameBytes = webpBytes + ByteArray(2) { 0x44 })
        val needConfirm = installer.install(downgrade)
        assertTrue(needConfirm is SkinInstaller.Result.NeedConfirm)
        val plan = (needConfirm as SkinInstaller.Result.NeedConfirm).plan
        assertEquals(SkinInstaller.Kind.DOWNGRADE, plan.kind)
        assertEquals(SkinError.CONFIRM_DOWNGRADE, plan.confirm?.error)

        val done = installer.install(downgrade, acceptDowngrade = true)
        assertTrue("$done", done is SkinInstaller.Result.Done)
        assertEquals("1.0.0", registry.current().entries[0].version)
    }

    @Test
    fun anUpgradeKeepsTheEnabledFlagAndTheActiveSelection() {
        val registry = SkinRegistry(filesDir).also { it.load() }
        val installer = installer(registry)
        assertTrue(installer.install(goodPack(version = "1.0.0")) is SkinInstaller.Result.Done)
        registry.activate("self.test.skin")
        registry.setEnabled("self.test.skin", false) // 会被拒（active 不能停用）
        assertTrue(registry.current().entries[0].enabled)

        assertTrue(
            installer.install(goodPack(version = "1.1.0"), acceptUpgrade = true) is SkinInstaller.Result.Done,
        )
        val state = registry.current()
        assertEquals("升级不能把用户的'使用中'弄丢", "self.test.skin", state.activeId)
        assertTrue(state.entries[0].enabled)
    }

    // ---- 失败面 ---------------------------------------------------------------

    @Test
    fun aMissingFrameFileIsNotFatalBecauseTheContractIsDirectoryBased() {
        // 包里只声明了 json、没有任何帧：仍可安装（帧的完整性由 videos/manifest 在 P3.3 验）。
        val pack = zip(
            manifestText = manifest(),
            entries = arrayOf("videos/manifest.json" to "{\"a\":1}".toByteArray()),
        )
        assertTrue(installer().install(pack) is SkinInstaller.Result.Done)
        assertTrue(File(installedDir(), "videos/manifest.json").isFile)
    }

    @Test
    fun aNonJsonVideosManifestIsRejectedByMagic() {
        val pack = zip(
            manifestText = manifest(),
            entries = arrayOf("videos/manifest.json" to "<html><body>hi".toByteArray()),
        )
        assertEquals(SkinError.ENTRY_MAGIC, errorOf(installer().install(pack)))
        assertFalse(installedDir().exists())
    }

    @Test
    fun uninstallRemovesBothTheDirectoryAndTheRegistration() {
        val registry = SkinRegistry(filesDir).also { it.load() }
        val installer = installer(registry)
        assertTrue(installer.install(goodPack()) is SkinInstaller.Result.Done)
        registry.activate("self.test.skin")

        assertTrue(installer.uninstall("self.test.skin") is SkinResult.Ok)
        assertFalse(installedDir().exists())
        assertTrue(registry.current().entries.isEmpty())
        assertNull(registry.current().activeId)
        // staging / trash 都不许残留
        assertFalse(File(File(filesDir, "characters/.staging"), "self.test.skin").exists())
        assertFalse(File(File(filesDir, "characters/.trash"), "self.test.skin").exists())
    }

    // ---- 版本比较 -------------------------------------------------------------

    @Test
    fun versionsAreComparedNumericallyNotLexicographically() {
        assertEquals(-1, SkinInstaller.compareVersions("0.1.0", "0.10.0"))
        assertEquals(1, SkinInstaller.compareVersions("0.10.0", "0.9.9"))
        assertEquals(0, SkinInstaller.compareVersions("1.0", "1.0.0"))
        assertEquals(0, SkinInstaller.compareVersions("1.0.0+placeholder", "1.0.0"))
        assertEquals(1, SkinInstaller.compareVersions("2", "1.9.9"))
    }

    // ---- registry 记账（2026-11-20 修：重算而非累加） ---------------------------

    @Test
    fun registryCountsMaterialFramesOnlyAndIgnoresOurOwnManifest() {
        val registry = SkinRegistry(filesDir).also { it.load() }
        val second = webpBytes + ByteArray(3) { 0x55 }
        val pack = zip(
            entries = arrayOf(
                "frames/idle/f_0001.webp" to webpBytes,
                "frames/idle/f_0002.webp" to second,
            ),
        )
        assertTrue(installer(registry).install(pack) is SkinInstaller.Result.Done)

        val entry = registry.current().entries[0]
        // 界面上写「N 个文件」时，用户理解的是动作帧数 ⇒ manifest.json 不算。
        assertEquals(2, entry.fileCount)
        assertEquals((webpBytes.size + second.size).toLong(), entry.bytes)
    }

    @Test
    fun anAddonMergeRecountsInsteadOfAccumulatingSoRepeatsStayExact() {
        val registry = SkinRegistry(filesDir).also { it.load() }
        val installer = installer(registry)
        assertTrue(installer.install(goodPack()) is SkinInstaller.Result.Done)

        val addonFrame = webpBytes + ByteArray(5) { 0x66 }
        val addon = zip(
            manifestText = manifest(),
            entries = arrayOf("frames/extra1/f_0001.webp" to addonFrame),
            extraTop = "part.json" to (
                """{"id":"self.test.skin","parts":["extra1"],"canvas":[240,320],""" +
                    """"clips":[{"name":"加餐","dir":"frames/extra1","frames":1}]}"""
                ).toByteArray(Charsets.UTF_8),
        )
        assertTrue(installer.install(addon) is SkinInstaller.Result.Done)

        val first = registry.current().entries[0]
        // 2 帧：主卷 1 + 增补 1；字节是两帧之和（manifest.json 不计）。
        assertEquals(2, first.fileCount)
        assertEquals((webpBytes.size + addonFrame.size).toLong(), first.bytes)

        // 同一卷再并一次：文件都已存在（逐个跳过），累加写法会在这里漏计 —— 重算是幂等的。
        assertTrue(installer.install(addon) is SkinInstaller.Result.Done)
        val twice = registry.current().entries[0]
        assertEquals("重复合并后数字必须不变", first.fileCount, twice.fileCount)
        assertEquals("重复合并后数字必须不变", first.bytes, twice.bytes)
    }

    // ---- 完整性断言（2026-11-20：重算只回答"有什么"，不回答"该有的都在不在"）-------

    @Test
    fun aTruncatedInstalledVolumeIsReportedInsteadOfCountedAsSuccess() {
        val registry = SkinRegistry(filesDir).also { it.load() }
        val installer = installer(registry)

        // 主卷声明 2 帧（2 个 clip 各 1 帧），正常装进去。
        val core = zip(
            extraTop = "part.json" to (
                """{"id":"self.test.skin","parts":["core"],"canvas":[240,320],""" +
                    """"clips":[{"name":"待机","dir":"frames/idle","frames":1},""" +
                    """{"name":"加餐","dir":"frames/food","frames":1}]}"""
                ).toByteArray(Charsets.UTF_8),
            entries = arrayOf(
                "frames/idle/f_0001.webp" to webpBytes,
                "frames/food/f_0001.webp" to (webpBytes + ByteArray(2) { 0x77 }),
            ),
        )
        assertTrue(installer.install(core) is SkinInstaller.Result.Done)
        assertEquals(2, registry.current().entries[0].fileCount)

        // 模拟 UB-36：一次中断把它弄成半残（帧文件没了，清单还在）。
        val victim = File(installedDir(), "frames/food/f_0001.webp")
        assertTrue("测试前提：帧文件必须存在", victim.isFile)
        assertTrue(victim.delete())

        // 再来一卷增补：重算会看到只有 1 帧，但清单说 2 帧 => 必须报"不完整"，不许静默记成功。
        val addon = zip(
            extraTop = "part.json" to (
                """{"id":"self.test.skin","parts":["extra1"],"canvas":[240,320],""" +
                    """"clips":[{"name":"加餐2","dir":"frames/food2","frames":1}]}"""
                ).toByteArray(Charsets.UTF_8),
            entries = arrayOf("frames/food2/f_0001.webp" to (webpBytes + ByteArray(3) { 0x66 })),
        )
        val result = installer.install(addon)
        assertEquals(SkinError.IO, errorOf(result))
        val message = (result as SkinInstaller.Result.Fail).issue.message
        assertTrue("要说清缺了多少：$message", message.contains("不完整"))
        // 失败时不许把残缺数记进 registry。
        assertEquals(2, registry.current().entries[0].fileCount)
    }
}
