package com.bigfish.dshpet.skin

import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 解压前空间预检（宪法第一部分第 1 条）。
 *
 * 两组断言：
 * 1. [SpaceBudget] 的纯边界（含「恰好等于需求」必须放行、负数/NaN 不许变成永远拦或永远放）；
 * 2. [SkinInstaller] 真的**在解压前**拒收，且**一个字节都没落到 characters/ 里**
 *    —— 这条是防回归的关键：空间不足时如果先建了 staging 目录再失败，用户磁盘上
 *    会留下半份垃圾，下次重装还得再擦一遍。
 */
class SpaceBudgetTest {

    private lateinit var filesDir: File
    private lateinit var workDir: File

    @Before
    fun setUp() {
        filesDir = Files.createTempDirectory("spacefiles").toFile()
        workDir = Files.createTempDirectory("spacezip").toFile()
    }

    @After
    fun tearDown() {
        filesDir.deleteRecursively()
        workDir.deleteRecursively()
    }

    // ---- 纯函数 -------------------------------------------------------------

    @Test
    fun requiredBytesIsOneAndAHalfTimesTheExpandedSize() {
        assertEquals(1_500L, SpaceBudget.requiredBytes(1_000L))
        // 向上取整：1501.5 → 1502，不能因为少算一字节就在边界上放行。
        assertEquals(1_502L, SpaceBudget.requiredBytes(1_001L))
    }

    @Test
    fun exactlyEnoughSpaceIsAccepted() {
        val required = SpaceBudget.requiredBytes(1_000L)
        assertEquals(
            "宪法口径是严格的 `<`：恰好等于需求必须放行",
            SpaceBudget.Verdict.Ok,
            SpaceBudget.check(1_000L, required),
        )
    }

    @Test
    fun oneByteShortIsRejected() {
        val required = SpaceBudget.requiredBytes(1_000L)
        val verdict = SpaceBudget.check(1_000L, required - 1)
        assertTrue("差一字节也必须拒", verdict is SpaceBudget.Verdict.NotEnough)
        verdict as SpaceBudget.Verdict.NotEnough
        assertEquals(required, verdict.requiredBytes)
        assertEquals(required - 1, verdict.availableBytes)
    }

    @Test
    fun unknownSizesNeverBlockTheUser() {
        assertEquals(SpaceBudget.Verdict.Unknown, SpaceBudget.check(0L, 10_000L))
        assertEquals(SpaceBudget.Verdict.Unknown, SpaceBudget.check(-5L, 10_000L))
        assertEquals(
            "StatFs 量不出来（0）时不拦，交给 IO 层报错",
            SpaceBudget.Verdict.Unknown,
            SpaceBudget.check(1_000L, 0L),
        )
    }

    @Test
    fun bogusRatioFallsBackToTheConstitutionalValue() {
        assertEquals(SpaceBudget.requiredBytes(1_000L), SpaceBudget.requiredBytes(1_000L, Double.NaN))
        assertEquals(SpaceBudget.requiredBytes(1_000L), SpaceBudget.requiredBytes(1_000L, 0.5))
    }

    @Test
    fun megabytesIsStableForDisplay() {
        assertEquals("1.0 MB", SpaceBudget.megabytes(1024L * 1024L))
        assertEquals("0.0 MB", SpaceBudget.megabytes(0L))
    }

    // ---- 安装层（注入可用空间）----------------------------------------------

    private val webpBytes: ByteArray = "RIFF".toByteArray() + ByteArray(4) { 0x24 } +
        "WEBPVP8L".toByteArray() + ByteArray(10) { 0x11 }

    private fun pack(): File {
        val file = File(workDir, "pack-${System.nanoTime()}.zip")
        val manifest = """{"id":"self.space.skin","name":"空间测试","version":"1.0.0","type":"skin",""" +
            """"kind":"content","api_version":"1","body_box":[10,20,110,220],""" +
            """"head_box":[30,20,90,80],"canvas":[240,320]}"""
        ZipOutputStream(file.outputStream()).use { out ->
            out.putNextEntry(ZipEntry("manifest.json"))
            out.write(manifest.toByteArray(Charsets.UTF_8))
            out.closeEntry()
            out.putNextEntry(ZipEntry("frames/idle/f_0001.webp"))
            out.write(webpBytes)
            out.closeEntry()
        }
        return file
    }

    private fun installer(available: Long): SkinInstaller {
        val registry = SkinRegistry(filesDir).also { it.load() }
        return SkinInstaller(filesDir, registry, availableBytes = { available })
    }

    @Test
    fun notEnoughSpaceIsRejectedBeforeAnythingIsWritten() {
        val result = installer(available = 1L).install(pack())
        assertTrue("应当是失败：$result", result is SkinInstaller.Result.Fail)
        val issue = (result as SkinInstaller.Result.Fail).issue
        assertEquals(SkinError.NO_SPACE, issue.error)
        assertEquals("DSKIN_NO_SPACE", issue.code)
        // 关键：连 staging 目录都不许建出来。
        val staging = com.bigfish.dshpet.assets.pipeline.AssetLayout.characterStaging(
            filesDir, "self.space.skin",
        )
        assertTrue("空间不足时不许留下 staging：${staging.path}", !staging.exists())
        val root = com.bigfish.dshpet.assets.pipeline.AssetLayout.characterRoot(
            filesDir, "self.space.skin",
        )
        assertTrue("空间不足时不许落盘：${root.path}", !root.exists())
    }

    @Test
    fun plentyOfSpaceLetsThePackThrough() {
        val result = installer(available = 1L shl 40).install(pack())
        val ok = result is SkinInstaller.Result.Done
        assertTrue("空间充足时应当装上：$result", ok)
    }
}