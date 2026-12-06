package com.bigfish.dshpet.plugin

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * **示例插件的产物**必须真的被格式层接受 —— 否则"第三方照文档能做出插件"这句话就是空的。
 *
 * ## 为什么这条测试要读真实产物而不是造一个 zip
 *
 * 造出来的 zip 只能证明"我写的解析器能读我写的 zip"。而示例插件的价值在于
 * **它经过了文档里写的整条工具链**（javac → jar → `d8 --min-api 30` → 打包），
 * 只有这条链真的产出一个被接受的东西，文档才成立。
 *
 * ## 它证明什么、不证明什么（必须写清）
 *
 * - ✅ 证明：产物的结构（有 `manifest.json`、有 `classes.dex`）、清单字段全部合法、
 *   `entryClass` 与源码里的类名一致、d8 真的产出了 dex；
 * - ❌ **不证明**：dex 在设备上能被 `DexClassLoader` 加载并 `newInstance` —— 那需要真机的 Dalvik/ART，
 *   JVM 单测做不到。这一条必须真机验证（见交接文档的验收清单）。
 */
class SamplePluginTest {

    /** 从测试工作目录往上找 `samples/balance-plugin/out 下的成品 zip`（Gradle 的 test 工作目录是 app 模块）。 */
    private fun locateSample(): File? {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        repeat(5) {
            val candidate = File(dir, "samples/balance-plugin/out/com.example.balance.zip")
            if (candidate.isFile) return candidate
            dir = dir?.parentFile
        }
        return null
    }

    @Test
    fun theBuiltSamplePluginIsAcceptedByTheFormatLayer() {
        val zip = locateSample()
        // 没构建过示例插件就跳过：这条测试依赖 samples/balance-plugin/build.cmd 的产物，
        // 不把"没构建"当成"格式坏了"。
        assumeTrue("示例插件还没构建（先跑 samples\\balance-plugin\\build.cmd）", zip != null)

        val report = when (val inspected = PluginArchive.inspect(zip!!)) {
            is PluginResult.Fail -> error("示例插件被包检查层拒绝：${inspected.message}")
            is PluginResult.Ok -> inspected.value
        }
        assertTrue("示例插件必须带 dex", report.dexNames.isNotEmpty())

        val manifest = when (val parsed = PluginManifest.parse(report.manifestText, hostVersionCode = com.bigfish.dshpet.BuildConfig.VERSION_CODE)) {
            is PluginResult.Fail -> error("示例插件的 manifest 不合法：${parsed.message}")
            is PluginResult.Ok -> parsed.value
        }
        assertEquals("com.example.balance", manifest.id)
        assertEquals("com.example.balance.BalancePlugin", manifest.entryClass)
        assertEquals(listOf("BALANCE"), manifest.capabilities.map { it.id })
        // 示例插件要演示 199 的五条动作通道 + 联网：六条权限一条不少。
        // （余额/喂食是 capability，不是权限，由启用/停用控制。）
        //
        // 3.3.0（2026-12-03）加这五条**不是为了功能，是为了界面可见性**：只声明 `NETWORK` 时
        // 授权页只长出一行，用户看不到任何变化 —— 而"界面零变化的批次不许交用户验收"。
        assertEquals(
            listOf("NETWORK:v1.hitokoto.cn", "SPEECH", "SOUND", "ANIMATION", "NOTIFY", "FILES"),
            manifest.permissions,
        )
        // 用途必须由插件作者写在 reasons 里：宿主不知道某个插件要权限干什么。
        for (permission in manifest.permissions) {
            assertTrue(
                "示例必须为 $permission 写明用途（reasons）",
                manifest.reasons[permission].orEmpty().isNotBlank(),
            )
        }
        // 示例的 minHostVersion 会随宿主版本漂：只要求"不高于当前宿主"，不写死具体数字。
        assertTrue(
            "示例要求 ${manifest.minHostVersion}，不该高于宿主 ${com.bigfish.dshpet.BuildConfig.VERSION_CODE}",
            manifest.minHostVersion <= com.bigfish.dshpet.BuildConfig.VERSION_CODE,
        )
    }

    @Test
    fun theBuiltSampleZipIsSmallEnoughForTheArchiveLimits() {
        val zip = locateSample()
        assumeTrue("示例插件还没构建", zip != null)
        // 示例只有 1.4KB 左右；这里钉的是"插件是纯代码，不该有几 MB"的直觉，防止有人把整包素材塞进来。
        assertTrue("示例插件不该超过 64KB（实际 ${zip!!.length()} B）", zip.length() < 64 * 1024)
    }
}
