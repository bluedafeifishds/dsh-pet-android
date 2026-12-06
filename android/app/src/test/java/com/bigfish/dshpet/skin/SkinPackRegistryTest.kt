package com.bigfish.dshpet.skin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 素材包分卷清单的解析与算术（dsh191）。
 *
 * 这份清单是"自动下载"的唯一事实来源：卷从哪来、多大、校验值是多少、能不能装。
 * 它错了的后果不是"界面难看"，而是**用户下了 1.4GB 才发现装不上**，
 * 所以这里的每条校验都配一个测试，尤其"没有主卷必须拒"和"主卷排最前"。
 */
class SkinPackRegistryTest {

    private val sha = "64d81c15c2ea85e1ae214490502504db084a650723056afa1d010399383e1c8c"

    private fun volume(
        name: String,
        bytes: Long = 100,
        unpacked: Long? = null,
        hash: String = sha,
        url: String = "https://github.com/x/y/releases/download/assets-v1/$name.zip",
    ): String {
        val unpackedField = unpacked?.let { "\"unpacked_bytes\":$it," } ?: ""
        return """{"name":"$name","bytes":$bytes,$unpackedField"sha256":"$hash","url":"$url"}"""
    }

    private fun registry(vararg volumes: String, schema: Int = 1): String =
        """{"schema":$schema,"packs":[{"id":"shenshen","name":"shenshen","version":"2.0.0",
           "canvas":[640,360],"app_min":"4.4.0","parts":[${volumes.joinToString(",")}]}]}"""

    @Test
    fun parses_a_core_plus_addons_and_sums_the_totals() {
        val parsed = SkinPackRegistry.parse(
            registry(
                volume("core", bytes = 100, unpacked = 100),
                volume("extra1", bytes = 200, unpacked = 300),
            ),
        )
        val plan = (parsed as RegistryParse.Ok).plan
        assertEquals("shenshen", plan.id)
        assertEquals("2.0.0", plan.version)
        assertEquals(listOf(640, 360), plan.canvas)
        assertEquals(2, plan.volumes.size)
        assertEquals(300L, plan.totalBytes)
        // unpacked 有声明值就用它，不是简单等于下载大小
        assertEquals(400L, plan.totalUnpackedBytes)
        assertEquals("core", plan.core?.name)
        assertEquals(listOf("extra1"), plan.extras.map { it.name })
    }

    /** 主卷必须排最前 —— 先下增补卷会装不上（[SkinInstaller] 会拒），别让用户白下。 */
    @Test
    fun core_is_ordered_before_addons_even_if_the_list_says_otherwise() {
        val parsed = SkinPackRegistry.parse(
            registry(volume("extra1"), volume("core"), volume("extra2")),
        )
        val plan = (parsed as RegistryParse.Ok).plan
        assertEquals("core", plan.volumes.first().name)
        assertEquals(listOf("core", "extra1", "extra2"), plan.volumes.map { it.name })
    }

    @Test
    fun missing_unpacked_bytes_falls_back_to_download_size() {
        val plan = (SkinPackRegistry.parse(registry(volume("core", bytes = 42))) as RegistryParse.Ok).plan
        assertEquals(42L, plan.totalUnpackedBytes)
    }

    /** 没有主卷就永远装不上：必须在下载之前拒掉，而不是下完 1.2GB 再说。 */
    @Test
    fun a_plan_without_core_is_rejected() {
        val parsed = SkinPackRegistry.parse(registry(volume("extra1"), volume("extra2")))
        assertTrue(parsed is RegistryParse.Err)
        assertTrue((parsed as RegistryParse.Err).reason.contains("主卷"))
    }

    @Test
    fun bad_schema_is_rejected() {
        val parsed = SkinPackRegistry.parse(registry(volume("core"), schema = 2))
        assertTrue(parsed is RegistryParse.Err)
    }

    @Test
    fun invalid_sha256_names_the_volume() {
        val parsed = SkinPackRegistry.parse(registry(volume("core"), volume("extra3", hash = "abc")))
        assertTrue(parsed is RegistryParse.Err)
        assertTrue((parsed as RegistryParse.Err).reason.contains("extra3"))
    }

    @Test
    fun non_http_url_is_rejected() {
        val parsed = SkinPackRegistry.parse(
            registry(volume("core", url = "file:///sdcard/core.zip")),
        )
        assertTrue(parsed is RegistryParse.Err)
    }

    @Test
    fun zero_or_negative_size_is_rejected() {
        assertTrue(SkinPackRegistry.parse(registry(volume("core", bytes = 0))) is RegistryParse.Err)
    }

    @Test
    fun duplicate_volume_names_are_rejected() {
        assertTrue(
            SkinPackRegistry.parse(registry(volume("core"), volume("core"))) is RegistryParse.Err,
        )
    }

    /** 空间算式：下载 + 解压 × 1.5（宪法那条预检的倍数，不能各写一套）。 */
    @Test
    fun required_space_adds_download_bytes_and_the_one_and_a_half_unpack_rule() {
        val plan = (SkinPackRegistry.parse(
            registry(volume("core", bytes = 1000, unpacked = 2000)),
        ) as RegistryParse.Ok).plan
        assertEquals(1000L + SpaceBudget.requiredBytes(2000L), plan.requiredBytes())
        assertEquals(4000L, plan.requiredBytes()) // 1000 + 2000*1.5
    }

    /** 卷名变成文件名时不能留路径分隔符（清单是外部输入）。 */
    @Test
    fun volume_names_are_sanitised_for_file_names() {
        assertEquals("core.zip", PackVolume.fileNameOf("core"))
        val evil = PackVolume.fileNameOf("../etc/passwd")
        assertTrue(evil.endsWith(".zip"))
        assertTrue("不能留下路径分隔符：$evil", !evil.contains("/"))
        assertTrue("不能留下上跳：$evil", !evil.contains(".."))
        assertEquals("extra1.zip", PackVolume.fileNameOf("extra1"))
        assertEquals("part.zip", PackVolume.fileNameOf(""))
    }

    @Test
    fun garbage_json_is_rejected_not_thrown() {
        assertTrue(SkinPackRegistry.parse("not json") is RegistryParse.Err)
        assertTrue(SkinPackRegistry.parse("{}") is RegistryParse.Err)
    }

    @Test
    fun the_shipped_registry_parses_into_seven_volumes() {
        // 这条用的是**真清单**（assets 里那份的副本），防"清单被改坏了没人发现"。
        val text = java.io.File("src/main/assets/skin/shenshen-2.0.0.registry.json")
            .takeIf { it.isFile }
            ?.readText(Charsets.UTF_8)
            ?: return // 从别的目录跑测试时跳过（CI 上工作目录固定为模块根，通常不会走到这）
        val plan = (SkinPackRegistry.parse(text) as RegistryParse.Ok).plan
        assertEquals("shenshen", plan.id)
        assertEquals(7, plan.volumes.size)
        assertEquals("core", plan.volumes.first().name)
        assertEquals(1_488_431_924L, plan.totalBytes)
        assertEquals(plan.totalBytes, plan.totalUnpackedBytes)
    }
}
