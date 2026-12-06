package com.bigfish.dshpet.skin

import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * P3.2 第二步：ZIP 安全层的六道闸。
 *
 * 这里全是真 zip（`ZipOutputStream` 现场造），因为要验的正是"zip 库读出来长什么样"——
 * 用 mock 就失去了意义（真实攻击面在 central directory 的元数据上）。
 */
class SkinZipTest {

    private lateinit var dir: File

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("skinzip").toFile()
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    // ---- 造包 -----------------------------------------------------------------

    private val manifestText =
        """{"id":"self.test.skin","name":"测试","version":"1.0.0","type":"skin",""" +
            """"body_box":[10,20,110,220],"head_box":[30,20,90,80],"canvas":[240,320]}"""

    private fun manifestBytes(text: String = manifestText): ByteArray = text.toByteArray(Charsets.UTF_8)

    private val webpBytes: ByteArray = "RIFF".toByteArray() + ByteArray(4) { 0x24 } +
        "WEBPVP8L".toByteArray() + ByteArray(10) { 0x11 }

    private fun buildZip(
        name: String = "pack.zip",
        entries: List<Pair<String, ByteArray>>,
    ): File {
        val file = File(dir, name)
        ZipOutputStream(file.outputStream()).use { out ->
            for ((entryName, bytes) in entries) {
                val entry = ZipEntry(entryName)
                out.putNextEntry(entry)
                out.write(bytes)
                out.closeEntry()
            }
        }
        return file
    }

    private fun packOf(vararg extra: Pair<String, ByteArray>): File = buildZip(
        entries = listOf("manifest.json" to manifestBytes()) +
            listOf("frames/idle/f_0001.webp" to webpBytes) +
            extra.toList(),
    )

    private fun errorOf(report: SkinResult<*>): SkinError {
        assertTrue("期望 Fail，实际 $report", report is SkinResult.Fail)
        return (report as SkinResult.Fail).issue.error
    }

    // ---- 正常路径 ---------------------------------------------------------------

    @Test
    fun aCleanPackPassesAndReportsItsEntries() {
        val report = SkinZip(packOf("LICENSE.txt" to "MIT".toByteArray())).inspect()
        assertTrue("$report", report is SkinResult.Ok)
        val value = (report as SkinResult.Ok).value
        assertEquals("manifest.json", value.manifest.name)
        // manifest 不算 payload；目录条目也不算。
        assertEquals(listOf("frames/idle/f_0001.webp", "LICENSE.txt"), value.payload.map { it.name })
    }

    @Test
    fun directoryEntriesAreAllowedButDoNotCountAsPayload() {
        val file = buildZip(
            entries = listOf(
                "manifest.json" to manifestBytes(),
                "frames/" to ByteArray(0),
                "frames/idle/" to ByteArray(0),
                "frames/idle/f_0001.webp" to webpBytes,
            ),
        )
        val value = (SkinZip(file).inspect() as SkinResult.Ok).value
        assertTrue(value.payload.none { it.isDirectory })
        assertEquals(1, value.payload.size)
    }

    // ---- 闸 1/2：包体与条目数 ---------------------------------------------------

    @Test
    fun aPackLargerThanTheLimitIsRejectedBeforeOpeningIt() {
        val file = packOf()
        val error = errorOf(SkinZip(file).inspect(SkinZip.Limits(maxZipBytes = 16)))
        assertEquals(SkinError.ENTRY_TOO_LARGE, error)
    }

    @Test
    fun tooManyEntriesIsRejected() {
        val file = buildZip(
            entries = listOf(
                "manifest.json" to manifestBytes(),
                "frames/a.webp" to webpBytes,
                "frames/b.webp" to webpBytes,
            ),
        )
        assertEquals(
            SkinError.TOO_MANY_ENTRIES,
            errorOf(SkinZip(file).inspect(SkinZip.Limits(maxEntries = 2))),
        )
        // 边界：正好等于上限要放行（否则"上限 2 只能放 1 个"这种差一错误很难发现）。
        assertTrue(SkinZip(file).inspect(SkinZip.Limits(maxEntries = 3)) is SkinResult.Ok)
    }

    // ---- 闸 3：路径安全 ---------------------------------------------------------

    @Test
    fun traversalEntriesAreRejected() {
        assertEquals(
            SkinError.PATH_UNSAFE,
            errorOf(SkinZip(packOf("../evil.webp" to webpBytes)).inspect()),
        )
        assertEquals(
            SkinError.PATH_UNSAFE,
            errorOf(SkinZip(packOf("frames/../../evil.webp" to webpBytes)).inspect()),
        )
    }

    @Test
    fun absolutePathsAndBackslashesAreRejected() {
        assertEquals(
            SkinError.PATH_UNSAFE,
            errorOf(SkinZip(packOf("/etc/passwd.webp" to webpBytes)).inspect()),
        )
        assertEquals(
            SkinError.PATH_UNSAFE,
            errorOf(SkinZip(packOf("frames\\idle\\a.webp" to webpBytes)).inspect()),
        )
    }

    @Test
    fun aNestedManifestDoesNotCountAsTheRootManifest() {
        val file = buildZip(
            entries = listOf(
                "inner/manifest.json" to manifestBytes(),
                "frames/idle/f_0001.webp" to webpBytes,
            ),
        )
        val result = SkinZip(file).inspect()
        assertEquals(SkinError.MANIFEST_MISSING, errorOf(result))
        assertTrue(
            "提示要指出它在子目录里",
            (result as SkinResult.Fail).issue.message.contains("inner/manifest.json"),
        )
    }

    @Test
    fun aPackWithoutManifestIsRejected() {
        val file = buildZip(entries = listOf("frames/idle/f_0001.webp" to webpBytes))
        assertEquals(SkinError.MANIFEST_MISSING, errorOf(SkinZip(file).inspect()))
    }

    // ---- 闸 4：重复条目 ---------------------------------------------------------

    @Test
    fun aDuplicateEntryIsRejected() {
        // 不能用 ZipOutputStream 造：它在 putNextEntry 就把重名挡了。
        // 真实攻击包是手工拼的（central directory 里两条同名），所以这里直接拼字节。
        val file = rawZip(
            listOf(
                "manifest.json" to manifestBytes(),
                "frames/idle/a.webp" to webpBytes,
                "frames/idle/a.webp" to webpBytes,
            ),
        )
        assertEquals(SkinError.ENTRY_DUPLICATE, errorOf(SkinZip(file).inspect()))
    }

    /** 手工拼 store 模式的 zip（不压缩），用来构造 java.util.zip 不肯产出的"坏"包。 */
    private fun rawZip(entries: List<Pair<String, ByteArray>>): File {
        val local = java.io.ByteArrayOutputStream()
        val central = java.io.ByteArrayOutputStream()
        var offset = 0
        for ((name, data) in entries) {
            val nameBytes = name.toByteArray(Charsets.UTF_8)
            val crc = java.util.zip.CRC32().apply { update(data) }.value
            local.write(little(30) {
                it.putInt(0x04034b50); it.putShort(10); it.putShort(0); it.putShort(0)
                it.putShort(0); it.putShort(0)
                it.putInt(crc.toInt()); it.putInt(data.size); it.putInt(data.size)
                it.putShort(nameBytes.size.toShort()); it.putShort(0)
            })
            local.write(nameBytes)
            local.write(data)

            central.write(little(46) {
                it.putInt(0x02014b50); it.putShort(10); it.putShort(10); it.putShort(0)
                it.putShort(0); it.putShort(0); it.putShort(0)
                it.putInt(crc.toInt()); it.putInt(data.size); it.putInt(data.size)
                it.putShort(nameBytes.size.toShort()); it.putShort(0); it.putShort(0)
                it.putShort(0); it.putShort(0); it.putInt(0); it.putInt(offset)
            })
            central.write(nameBytes)
            offset += 30 + nameBytes.size + data.size
        }
        val cdBytes = central.toByteArray()
        val end = little(22) {
            it.putInt(0x06054b50); it.putShort(0); it.putShort(0)
            it.putShort(entries.size.toShort()); it.putShort(entries.size.toShort())
            it.putInt(cdBytes.size); it.putInt(offset); it.putShort(0)
        }
        val file = File(dir, "raw-${entries.size}-${System.nanoTime()}.zip")
        file.outputStream().use { out ->
            out.write(local.toByteArray())
            out.write(cdBytes)
            out.write(end)
        }
        return file
    }

    private fun little(size: Int, block: (java.nio.ByteBuffer) -> Unit): ByteArray {
        val buffer = java.nio.ByteBuffer.allocate(size).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        block(buffer)
        return buffer.array()
    }

    // ---- 闸 5：扩展名白/黑名单（用户红线：夹带私货整包拒收）--------------------

    @Test
    fun voiceModelsAndBinariesAreRejectedOutright() {
        val forbidden = listOf(
            "audio/vo_1.ogg",
            "tts/model.onnx",
            "tts/model.bin",
            "payload/evil.apk",
            "lib/arm64/libx.so",
            "pages/index.html",
            "tool.js",
        )
        for (name in forbidden) {
            val file = packOf(name to ByteArray(8))
            val error = errorOf(SkinZip(file).inspect())
            assertEquals("$name 应该被拒", SkinError.ENTRY_EXTENSION, error)
        }
    }

    @Test
    fun unknownOrMissingExtensionsAreRejected() {
        assertEquals(
            SkinError.ENTRY_EXTENSION,
            errorOf(SkinZip(packOf("art/source.psd" to ByteArray(8))).inspect()),
        )
        assertEquals(
            SkinError.ENTRY_EXTENSION,
            errorOf(SkinZip(packOf("frames/idle/README" to ByteArray(8))).inspect()),
        )
    }

    @Test
    fun jpegAndPngAreStillAllowedButGifIsNotInTheContract() {
        val ok = packOf("frames/a.png" to webpBytes, "frames/b.jpeg" to webpBytes)
        assertTrue(SkinZip(ok).inspect() is SkinResult.Ok)
        // gif 是动图，形象包契约里没有它（帧序列一律 webp/png）。
        assertEquals(
            SkinError.ENTRY_EXTENSION,
            errorOf(SkinZip(packOf("frames/c.gif" to ByteArray(8))).inspect()),
        )
    }

    // ---- 闸 6：体积与压缩比 -----------------------------------------------------

    @Test
    fun anOversizedEntryIsRejected() {
        val file = packOf("frames/big.webp" to ByteArray(4096))
        assertEquals(
            SkinError.ENTRY_TOO_LARGE,
            errorOf(SkinZip(file).inspect(SkinZip.Limits(maxEntryBytes = 1024))),
        )
    }

    @Test
    fun anOversizedExpandedTotalIsRejected() {
        val file = packOf(
            "frames/a.webp" to ByteArray(1500),
            "frames/b.webp" to ByteArray(1500),
        )
        assertEquals(
            SkinError.EXPANDED_TOO_LARGE,
            errorOf(SkinZip(file).inspect(SkinZip.Limits(maxEntryBytes = 4096, maxExpandedBytes = 2000))),
        )
    }

    @Test
    fun aZipBombRatioIsRejected() {
        // 2MB 全零 → 压缩后几 KB，压缩比上千倍。
        val file = packOf("frames/bomb.webp" to ByteArray(2 * 1024 * 1024))
        val limits = SkinZip.Limits(maxRatio = 10, ratioFloorBytes = 1024 * 1024)
        assertEquals(SkinError.EXPANDED_TOO_LARGE, errorOf(SkinZip(file).inspect(limits)))
    }

    // ---- manifest 读取 ----------------------------------------------------------

    @Test
    fun readManifestReturnsTheTextAndStripsTheBom() {
        val withBom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + manifestBytes()
        val file = buildZip(entries = listOf("manifest.json" to withBom, "frames/a.webp" to webpBytes))
        val text = (SkinZip(file).readManifest() as SkinResult.Ok).value
        assertTrue(text, text.startsWith("{"))
        // 剥掉 BOM 之后必须能被 manifest 校验层直接吃下去。
        assertTrue(SkinManifest.fromJson(text) is SkinResult.Ok)
    }

    @Test
    fun anOversizedManifestIsRejectedInsteadOfRead() {
        val file = packOf()
        assertEquals(
            SkinError.ENTRY_TOO_LARGE,
            errorOf(SkinZip(file).readManifest(SkinZip.Limits(maxManifestBytes = 16))),
        )
    }

    @Test
    fun aManifestThatIsNotJsonIsRejectedByMagicCheck() {
        val file = buildZip(entries = listOf("manifest.json" to "hello".toByteArray()))
        assertEquals(SkinError.ENTRY_MAGIC, errorOf(SkinZip(file).readManifest()))
    }

    @Test
    fun aNonZipFileFailsWithAnIoErrorInsteadOfThrowing() {
        val fake = File(dir, "fake.zip")
        fake.writeText("not a zip at all")
        assertEquals(SkinError.IO, errorOf(SkinZip(fake).inspect()))
    }

    // ---- copyEntry --------------------------------------------------------------

    @Test
    fun copyEntryWritesTheBytesAndRefusesTraversal() {
        val file = packOf()
        val report = (SkinZip(file).inspect() as SkinResult.Ok).value
        val entry = report.payload.first { it.name.endsWith(".webp") }
        val dst = File(dir, "out/frame.webp")
        val copied = SkinZip(file).copyEntry(entry, dst)
        assertTrue("$copied", copied is SkinResult.Ok)
        assertEquals(entry.expandedBytes, dst.length())
        assertEquals(webpBytes.size.toLong(), dst.length())

        val evil = SkinZip.Entry("../evil.webp", 8, 8)
        assertEquals(SkinError.PATH_UNSAFE, errorOf(SkinZip(file).copyEntry(evil, File(dir, "x"))))
    }

    // ---- magic number -----------------------------------------------------------

    @Test
    fun magicNumbersMatchTheirExtensions() {
        assertTrue(SkinZip.magicMatches("a.webp", webpBytes))
        assertFalse("改了后缀的假图必须露馅", SkinZip.magicMatches("a.webp", "RIFFxxxxJUNK".toByteArray()))
        assertTrue(
            SkinZip.magicMatches(
                "a.png",
                byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A),
            ),
        )
        assertTrue(
            SkinZip.magicMatches(
                "a.jpg",
                byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()),
            ),
        )
        assertTrue(SkinZip.magicMatches("manifest.json", "  \n{\"a\":1}".toByteArray()))
        assertFalse(SkinZip.magicMatches("manifest.json", "<html>".toByteArray()))
        assertTrue(SkinZip.magicMatches("LICENSE.txt", ByteArray(0)))
        assertFalse(SkinZip.magicMatches("a.apk", ByteArray(64) { 'P'.code.toByte() }))
    }
}
