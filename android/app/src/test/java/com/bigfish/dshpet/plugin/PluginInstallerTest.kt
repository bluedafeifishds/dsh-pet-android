package com.bigfish.dshpet.plugin

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 导入流程：新装 → 升级要确认 → 降级要确认 → 同版本重装要确认 → 授权不跟包走。
 *
 * 全部真跑 zip（`PluginArchive` 真的解包），不是 mock。
 */
class PluginInstallerTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun manifest(
        version: String = "1.0.0",
        versionCode: Int = 1,
        caps: String = """["BALANCE"]""",
        perms: String = """["NETWORK:example.com"]""",
        id: String = "com.example.balance",
    ): String = """{"schema":1,"id":"$id","name":"余额显示","version":"$version",""" +
        """"versionCode":$versionCode,"author":"某某","description":"测试","minHostVersion":87,""" +
        """"entryClass":"com.example.balance.BalancePlugin","capabilities":$caps,"permissions":$perms}"""

    private fun zip(
        manifestText: String = manifest(),
        dex: ByteArray = ByteArray(32) { 0x42 },
        name: String = "p-${System.nanoTime()}.zip",
    ): File {
        val file = File(temp.root, name)
        ZipOutputStream(file.outputStream()).use { out ->
            out.putNextEntry(ZipEntry(PluginArchive.MANIFEST))
            out.write(manifestText.toByteArray(Charsets.UTF_8))
            out.closeEntry()
            out.putNextEntry(ZipEntry(PluginArchive.DEX))
            out.write(dex)
            out.closeEntry()
        }
        return file
    }

    private fun filesDir(): File = temp.newFolder("files-${System.nanoTime()}")

    private fun installer(filesDir: File, registry: PluginRegistry) =
        PluginInstaller(filesDir, registry, hostVersionCode = 87, clock = { 1_700_000_000_000L })

    @Test
    fun aFreshInstallLandsTheDexAndRegistersThePluginWithNothingGranted() {
        val dir = filesDir()
        val registry = PluginRegistry(dir).also { it.load() }
        val result = installer(dir, registry).install(zip())
        assertTrue("$result", result is PluginInstaller.Result.Done)
        val record = (result as PluginInstaller.Result.Done).record
        assertEquals("com.example.balance", record.id)
        assertEquals("新装的插件不该自带任何授权：用户还没点过", emptySet<String>(), record.granted)
        assertFalse("新装也不该自动启用", record.enabled)
        assertTrue(File(record.dexPath, "classes.dex").isFile)
        assertNotNull(registry.current().find("com.example.balance"))
    }


    @Test
    fun theDexLandsReadOnlyBecauseAndroidRefusesWritableDexFiles() {
        // 真机实测（GT2 / Android 15）：dex 可写时 `DexClassLoader` 直接抛
        // `SecurityException: Writable dex file '…' is not allowed.` —— 插件永远启用不了。
        // 这条钉住"装完就是只读"，否则升级包会把这个坑重新引入一次。
        val dir = filesDir()
        val registry = PluginRegistry(dir).also { it.load() }
        val result = installer(dir, registry).install(zip())
        assertTrue("$result", result is PluginInstaller.Result.Done)
        val record = (result as PluginInstaller.Result.Done).record
        val dex = File(record.dexPath, "classes.dex")
        assertTrue("dex 必须还在", dex.isFile)
        assertFalse("装完的 dex 必须是只读（Android 14+ 只加载只读 dex）", dex.canWrite())
    }
    @Test
    fun aHigherVersionCodeAsksBeforeUpgrading() {
        val dir = filesDir()
        val registry = PluginRegistry(dir).also { it.load() }
        val installer = installer(dir, registry)
        assertTrue(installer.install(zip()) is PluginInstaller.Result.Done)

        val upgrade = zip(manifestText = manifest(version = "1.1.0", versionCode = 2), dex = ByteArray(40))
        val needConfirm = installer.install(upgrade)
        assertTrue("升级必须先问过用户", needConfirm is PluginInstaller.Result.NeedConfirm)
        val plan = (needConfirm as PluginInstaller.Result.NeedConfirm).plan
        assertEquals(PluginInstaller.Kind.UPGRADE, plan.kind)
        assertTrue("弹窗要能说清 1.0.0 → 1.1.0", plan.reason.contains("1.1.0"))
        assertEquals("还没确认时旧版本不能动", 1, registry.current().find("com.example.balance")!!.versionCode)

        val done = installer.install(upgrade, acceptUpgrade = true)
        assertTrue("$done", done is PluginInstaller.Result.Done)
        assertEquals(2, registry.current().find("com.example.balance")!!.versionCode)
    }

    @Test
    fun aDowngradeIsOfferedWithAWarning() {
        val dir = filesDir()
        val registry = PluginRegistry(dir).also { it.load() }
        val installer = installer(dir, registry)
        assertTrue(installer.install(zip(manifestText = manifest(version = "2.0.0", versionCode = 5))) is PluginInstaller.Result.Done)

        val downgrade = zip(manifestText = manifest(version = "1.0.0", versionCode = 1))
        val needConfirm = installer.install(downgrade)
        assertTrue(needConfirm is PluginInstaller.Result.NeedConfirm)
        val plan = (needConfirm as PluginInstaller.Result.NeedConfirm).plan
        assertEquals(PluginInstaller.Kind.DOWNGRADE, plan.kind)
        assertTrue("要说清降级风险：${plan.reason}", plan.reason.contains("降级"))
    }

    @Test
    fun theSameVersionWithTheSameContentIsJustAConfirmNotAnError() {
        val dir = filesDir()
        val registry = PluginRegistry(dir).also { it.load() }
        val installer = installer(dir, registry)
        val same = zip(name = "same.zip")
        assertTrue(installer.install(same) is PluginInstaller.Result.Done)

        val again = installer.install(same)
        assertTrue(again is PluginInstaller.Result.NeedConfirm)
        val plan = (again as PluginInstaller.Result.NeedConfirm).plan
        assertEquals(PluginInstaller.Kind.SAME_VERSION, plan.kind)
        assertTrue("已经装过要说人话：${plan.reason}", plan.reason.contains("已经装过"))
    }

    @Test
    fun theSameVersionCodeWithDifferentContentIsFlaggedAsAuthorRespin() {
        val dir = filesDir()
        val registry = PluginRegistry(dir).also { it.load() }
        val installer = installer(dir, registry)
        assertTrue(installer.install(zip(dex = ByteArray(32) { 0x01 })) is PluginInstaller.Result.Done)

        val respin = zip(dex = ByteArray(32) { 0x02 })
        val needConfirm = installer.install(respin)
        val plan = (needConfirm as PluginInstaller.Result.NeedConfirm).plan
        assertTrue("同版本号不同内容要说明：${plan.reason}", plan.reason.contains("内容不同"))
    }

    @Test
    fun aReinstallKeepsOnlyTheGrantsTheNewPackageStillAsksFor() {
        val dir = filesDir()
        val registry = PluginRegistry(dir).also { it.load() }
        val installer = installer(dir, registry)
        assertTrue(installer.install(zip()) is PluginInstaller.Result.Done)
        registry.setGranted("com.example.balance", "NETWORK:example.com", true)
        assertEquals(setOf("NETWORK:example.com"), registry.current().find("com.example.balance")!!.granted)

        // 新版只申请另一个域名 ⇒ 旧的 example.com 授权必须自动失效。
        val v2 = zip(
            manifestText = manifest(version = "1.1.0", versionCode = 2, caps = """["FEED"]""", perms = """["NETWORK:other.com"]"""),
        )
        assertTrue(installer.install(v2, acceptUpgrade = true) is PluginInstaller.Result.Done)
        assertEquals(
            "新版不要的权限不能留在授权里（否则下次它又申请就白送了）",
            emptySet<String>(),
            registry.current().find("com.example.balance")!!.granted,
        )
    }

    @Test
    fun aBrokenPackageNeverTouchesTheInstalledOne() {
        val dir = filesDir()
        val registry = PluginRegistry(dir).also { it.load() }
        val installer = installer(dir, registry)
        assertTrue(installer.install(zip()) is PluginInstaller.Result.Done)
        val before = File(registry.current().find("com.example.balance")!!.dexPath, "classes.dex").readBytes()

        // 缺 dex 的包：在解包之前就该被拒，旧插件一个字节都不能变。
        val broken = File(temp.root, "broken.zip")
        ZipOutputStream(broken.outputStream()).use { out ->
            out.putNextEntry(ZipEntry(PluginArchive.MANIFEST))
            out.write(manifest(version = "9.9.9", versionCode = 99).toByteArray())
            out.closeEntry()
        }
        val result = installer.install(broken, acceptUpgrade = true)
        assertEquals(PluginError.NO_DEX, (result as PluginInstaller.Result.Fail).error)
        assertEquals(1, registry.current().find("com.example.balance")!!.versionCode)
        assertTrue(
            "旧版本的 dex 必须原样还在",
            before.contentEquals(File(registry.current().find("com.example.balance")!!.dexPath, "classes.dex").readBytes()),
        )
    }

    @Test
    fun grantRefusesAPermissionThePackageNeverAskedFor() {
        val dir = filesDir()
        val registry = PluginRegistry(dir).also { it.load() }
        val installer = installer(dir, registry)
        assertTrue(installer.install(zip()) is PluginInstaller.Result.Done)

        val ok = installer.grantId("com.example.balance", "NETWORK:example.com")
        assertTrue(ok is PluginResult.Ok)
        assertTrue(registry.current().find("com.example.balance")!!.granted.contains("NETWORK:example.com"))

        val refused = installer.grantId("com.example.balance", "NETWORK:not-requested.com")
        assertEquals(PluginError.UNKNOWN_PERMISSION, (refused as PluginResult.Fail).error)
        assertFalse(registry.current().find("com.example.balance")!!.granted.contains("NETWORK:not-requested.com"))
    }

    @Test
    fun revokeTakesEffectImmediatelyForTheGate() {
        val dir = filesDir()
        val registry = PluginRegistry(dir).also { it.load() }
        val installer = installer(dir, registry)
        assertTrue(installer.install(zip()) is PluginInstaller.Result.Done)
        registry.setEnabled("com.example.balance", true)
        installer.grantId("com.example.balance", "NETWORK:example.com")

        val gate = PluginGate(registry)
        assertNull(gate.checkId("com.example.balance", "NETWORK:example.com"))
        installer.revokeId("com.example.balance", "NETWORK:example.com")
        assertEquals(
            PluginDeny.PERMISSION_MISSING,
            gate.checkId("com.example.balance", "NETWORK:example.com"),
        )
    }
}
