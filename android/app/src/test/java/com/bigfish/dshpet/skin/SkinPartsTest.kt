package com.bigfish.dshpet.skin

import com.bigfish.dshpet.assets.pipeline.AssetLayout
import com.bigfish.dshpet.pool.Json
import com.bigfish.dshpet.pool.JsonValue
import com.bigfish.dshpet.pool.field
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
 * dsh152：4.4 官方**分卷素材包**（`part.json` + 只有 box 的 `manifest.json`）。
 *
 * 用户原话：「检查一下剩下的动作素材没有装上去」。真因有三层，这个文件把三层都钉住：
 * 1. `manifest.json` 里没有 id/version → 旧实现在 `id 非法` 就整包拒收；
 * 2. 动作清单只存在于 `part.json` → 装上也不会登记任何动作；
 * 3. 七个卷共用同一个 id → 第 2..7 卷会被"同版本已存在"拒掉，必须走合并。
 */
class SkinPartsTest {

    private lateinit var filesDir: File
    private lateinit var workDir: File

    @Before
    fun setUp() {
        filesDir = Files.createTempDirectory("partfiles").toFile()
        workDir = Files.createTempDirectory("partzip").toFile()
    }

    @After
    fun tearDown() {
        filesDir.deleteRecursively()
        workDir.deleteRecursively()
    }

    private val webpBytes: ByteArray = "RIFF".toByteArray() + ByteArray(4) { 0x24 } +
        "WEBPVP8L".toByteArray() + ByteArray(10) { 0x11 }

    // ---- 造包（形状与官方 shenshen 包一致）--------------------------------

    private val boxOnlyManifest = """{"body_box":[212,60,428,330],"head_box":[185,60,436,195]}"""

    private fun partJson(
        id: String = "shenshen",
        name: String = "shenshen",
        part: String = "core",
        clips: String = """{"name":"待机呼吸休闲","category":"idle","dir":"anim/idle/待机呼吸休闲","frames":1,"fps":24.0}""",
    ): String = """{"schema":1,"id":"$id","name":"$name","canvas":[640,360],"fps":24.0,""" +
        """"parts":["$part"],"clips":[$clips]}"""

    private fun pack(
        fileName: String,
        part: String,
        clips: String,
        dirs: Map<String, String>,
    ): File {
        val file = File(workDir, fileName)
        ZipOutputStream(file.outputStream()).use { out ->
            listOf(
                "manifest.json" to boxOnlyManifest.toByteArray(Charsets.UTF_8),
                "part.json" to partJson(part = part, clips = clips).toByteArray(Charsets.UTF_8),
            ).forEach { (name, bytes) ->
                out.putNextEntry(ZipEntry(name))
                out.write(bytes)
                out.closeEntry()
            }
            for ((dir, frame) in dirs) {
                out.putNextEntry(ZipEntry("$dir/$frame"))
                out.write(webpBytes)
                out.closeEntry()
            }
        }
        return file
    }

    private fun installer(registry: SkinRegistry) = SkinInstaller(filesDir, registry)

    private fun freshRegistry() = SkinRegistry(filesDir).also { it.load() }

    // ---- part.json 解析 ------------------------------------------------------

    @Test
    fun `part json keeps identity clips and the volume name`() {
        val info = PartInfo.fromJson(partJson())!!
        assertEquals("shenshen", info.id)
        assertEquals(640, info.canvas!![0])
        assertEquals(listOf("core"), info.parts)
        assertEquals(1, info.clips.size)
        assertEquals("待机呼吸休闲", info.clips[0].name)
        assertEquals("idle", info.clips[0].category)
        assertTrue("core 是主卷", info.isCore)
    }

    @Test
    fun `extra volumes are addons`() {
        assertFalse(PartInfo.fromJson(partJson(part = "extra1"))!!.isCore)
        assertFalse(PartInfo.fromJson(partJson(part = "extra6"))!!.isCore)
    }

    @Test
    fun `part json rejects unsafe ids and paths`() {
        assertNull(PartInfo.fromJson(partJson(id = "../evil")))
        // 单条动作目录越界只丢**这一条**，不该让整个分卷作废（包里其它动作还能用）。
        val bad = PartInfo.fromJson(partJson(clips = """{"name":"x","dir":"../etc/passwd"}"""))!!
        assertTrue(bad.clips.isEmpty())
    }

    // ---- 主卷安装 -----------------------------------------------------------

    @Test
    fun `a core volume installs with its clips written into the manifest`() {
        val registry = freshRegistry()
        val zip = pack(
            "core.zip", "core",
            """{"name":"待机呼吸休闲","category":"idle","dir":"anim/idle/待机呼吸休闲","fps":24.0},""" +
                """{"name":"东张西望","category":"turn","dir":"anim/turn/东张西望","fps":24.0}""",
            mapOf("anim/idle/待机呼吸休闲" to "f_0001.webp", "anim/turn/东张西望" to "f_0001.webp"),
        )

        val result = installer(registry).install(zip)
        assertTrue("$result", result is SkinInstaller.Result.Done)
        val entry = (result as SkinInstaller.Result.Done).entry
        assertEquals("shenshen", entry.id)
        assertEquals(SkinInstaller.PART_VERSION, entry.version)

        val manifest = Json.parse(
            File(AssetLayout.characterRoot(filesDir, "shenshen"), AssetLayout.MANIFEST).readText(),
        ) as JsonValue.Obj
        val clips = (manifest.field("clips") as? JsonValue.Arr)?.items.orEmpty()
        assertEquals("两个动作都要登记", 2, clips.size)
        // 装出来的目录必须能被 catalog 直接读——这是"装上了"的唯一判据
        val actions = SkinCatalog.readManifestClips(AssetLayout.characterRoot(filesDir, "shenshen"))!!
        assertEquals(2, actions.size)
        assertEquals("idle", actions.getValue("anim/idle/待机呼吸休闲").group)
    }

    // ---- 增补卷合并 ---------------------------------------------------------

    private fun installCore(registry: SkinRegistry) {
        val core = pack(
            "core.zip", "core",
            """{"name":"待机呼吸休闲","category":"idle","dir":"anim/idle/待机呼吸休闲","fps":24.0}""",
            mapOf("anim/idle/待机呼吸休闲" to "f_0001.webp"),
        )
        assertTrue(installer(registry).install(core) is SkinInstaller.Result.Done)
    }

    @Test
    fun `an extra volume merges clips and files into the installed core`() {
        val registry = freshRegistry()
        installCore(registry)

        val extra = pack(
            "extra1.zip", "extra1",
            """{"name":"吃白饭","category":"random","dir":"anim/random/吃白饭","fps":24.0}""",
            mapOf("anim/random/吃白饭" to "f_0001.webp"),
        )
        val result = installer(registry).install(extra)
        assertTrue("$result", result is SkinInstaller.Result.Done)
        val entry = (result as SkinInstaller.Result.Done).entry
        assertEquals("增补卷不改版本", SkinInstaller.PART_VERSION, entry.version)
        assertEquals("增补卷并入后文件数累加", 2, entry.fileCount)

        val root = AssetLayout.characterRoot(filesDir, "shenshen")
        assertTrue("动作帧要真落盘", File(root, "anim/random/吃白饭/f_0001.webp").isFile)
        assertTrue("主卷的帧不能被删", File(root, "anim/idle/待机呼吸休闲/f_0001.webp").isFile)
        val actions = SkinCatalog.readManifestClips(root)!!
        assertEquals(2, actions.size)
        assertNotNull(actions["anim/random/吃白饭"])
    }

    @Test
    fun `importing the same extra twice does not duplicate clips`() {
        val registry = freshRegistry()
        installCore(registry)
        val extra = pack(
            "extra1.zip", "extra1",
            """{"name":"吃白饭","category":"random","dir":"anim/random/吃白饭","fps":24.0}""",
            mapOf("anim/random/吃白饭" to "f_0001.webp"),
        )
        installer(registry).install(extra)
        val second = installer(registry).install(extra)
        assertTrue("$second", second is SkinInstaller.Result.Done)
        assertEquals("重复导入是幂等的", 2, (second as SkinInstaller.Result.Done).entry.fileCount)

        val clips = (Json.parse(
            File(AssetLayout.characterRoot(filesDir, "shenshen"), AssetLayout.MANIFEST).readText(),
        ) as JsonValue.Obj).field("clips") as JsonValue.Arr
        assertEquals("动作清单不许出现重复项", 2, clips.items.size)
    }

    @Test
    fun `an extra volume without the core is refused`() {
        val registry = freshRegistry()
        val extra = pack(
            "extra1.zip", "extra1",
            """{"name":"吃白饭","category":"random","dir":"anim/random/吃白饭","fps":24.0}""",
            mapOf("anim/random/吃白饭" to "f_0001.webp"),
        )
        val result = installer(registry).install(extra)
        assertTrue("$result", result is SkinInstaller.Result.Fail)
        assertTrue(
            (result as SkinInstaller.Result.Fail).issue.message.contains("先装主包"),
        )
        assertTrue("没装成功就不该出现在登记簿里", registry.current().find("shenshen") == null)
    }

    // ---- 必需组兜底 ---------------------------------------------------------

    @Test
    fun `required groups fall back to an action with the same group`() {
        val actions = linkedMapOf(
            "anim/idle/待机呼吸休闲" to SkinCatalog.Action(
                "待机呼吸休闲", 24.0, listOf("a"), 0, "idle",
            ),
            "anim/random/吃白饭" to SkinCatalog.Action("吃白饭", 24.0, listOf("b"), 0, "random"),
        )
        val map = SkinCatalog.mapGroupsByGroup(actions)
        assertEquals("anim/idle/待机呼吸休闲", map["idle"])
        assertEquals("没有 move 组时退回 idle", "anim/idle/待机呼吸休闲", map["move"])
        assertEquals("没有 drag 组时退回 idle", "anim/idle/待机呼吸休闲", map["drag"])
    }

    @Test
    fun `clip key is unique for distinct chinese dirs`() {
        val a = SkinCatalog.clipKey("anim/random/吃白饭")
        val b = SkinCatalog.clipKey("anim/random/吃青团")
        assertTrue("不同目录必须得到不同 id", a != b)
        assertFalse(a.contains("/"))
        assertFalse(a.contains("#"))
    }
}
