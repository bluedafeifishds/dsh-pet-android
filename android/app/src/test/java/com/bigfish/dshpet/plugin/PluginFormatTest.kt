package com.bigfish.dshpet.plugin

import com.bigfish.dshpet.plugin.api.NetworkPermission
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
 * 插件包格式的地基单测：manifest 校验、zip 体检、安全解包、登记表、权限门面。
 *
 * 这些是**纯 JVM** 的（不碰 Android），所以能真跑文件、真跑 zip。
 */
class PluginFormatTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun manifest(
        id: String = "com.example.balance",
        name: String = "余额显示",
        version: String = "1.0.0",
        versionCode: Int = 1,
        schema: Int = 1,
        minHost: Int = 87,
        entry: String = "com.example.balance.BalancePlugin",
        caps: String = """["BALANCE"]""",
        perms: String = """["NETWORK:example.com"]""",
        extra: String = "",
    ): String = """{"schema":$schema,"id":"$id","name":"$name","version":"$version",""" +
        """"versionCode":$versionCode,"author":"某某","description":"测试插件",""" +
        """"minHostVersion":$minHost,"entryClass":"$entry","capabilities":$caps,"permissions":$perms""" +
        (if (extra.isEmpty()) "" else ",$extra") + "}"

    private fun zip(
        name: String = "plugin-${System.nanoTime()}.zip",
        manifestText: String = manifest(),
        entries: List<Pair<String, ByteArray>> = listOf(
            "classes.dex" to ByteArray(64) { 0x64 },
        ),
    ): File {
        val file = File(temp.root, name)
        ZipOutputStream(file.outputStream()).use { out ->
            out.putNextEntry(ZipEntry(PluginArchive.MANIFEST))
            out.write(manifestText.toByteArray(Charsets.UTF_8))
            out.closeEntry()
            for ((entryName, bytes) in entries) {
                out.putNextEntry(ZipEntry(entryName))
                out.write(bytes)
                out.closeEntry()
            }
        }
        return file
    }

    // ---- manifest -----------------------------------------------------------

    // ---- NETWORK（dsh198）--------------------------------------------------

    @Test
    fun aNetworkPermissionMustNameAHostAndNothingElse() {
        // 合法：正常域名、大小写不敏感、归一化成小写
        assertEquals("NETWORK:api.github.com", NetworkPermission.idOf("API.GitHub.com"))
        assertEquals("api.github.com", NetworkPermission.hostOf("NETWORK:api.github.com"))
        // 非法：没有点（单个词不是域名）、带协议、带路径、带端口、带用户信息、通配符
        assertNull(NetworkPermission.hostOf("NETWORK:localhost"))
        assertNull(NetworkPermission.hostOf("NETWORK:https://api.github.com"))
        assertNull(NetworkPermission.hostOf("NETWORK:api.github.com/path"))
        assertNull(NetworkPermission.hostOf("NETWORK:api.github.com:443"))
        assertNull(NetworkPermission.hostOf("NETWORK:user@api.github.com"))
        assertNull(NetworkPermission.hostOf("NETWORK:*.github.com"))
        // 基名本身不是一条合法授权（它是枚举里的名字，不是某个域名的许可）
        assertNull(NetworkPermission.hostOf("NETWORK"))
    }

    @Test
    fun aGoodManifestParsesIntoCapabilitiesAndPermissions() {
        val result = PluginManifest.parse(manifest(), hostVersionCode = 87)
        assertTrue("$result", result is PluginResult.Ok)
        val parsed = (result as PluginResult.Ok).value
        assertEquals("com.example.balance", parsed.id)
        assertEquals(87, parsed.minHostVersion)
        assertEquals(listOf("BALANCE"), parsed.capabilities.map { it.id })
        assertEquals(listOf("NETWORK:example.com"), parsed.permissions)
    }

    @Test
    fun anUnknownCapabilityIsRejectedWithItsName() {
        // 宁可装不上，也不装一个"能力列表里有一半我们不认识"的插件。
        val result = PluginManifest.parse(manifest(caps = """["BALANCE","TELEPORT"]"""), hostVersionCode = 87)
        assertEquals(PluginError.UNKNOWN_CAPABILITY, (result as PluginResult.Fail).error)
        assertTrue("要说清是哪个能力：${result.message}", result.message.contains("TELEPORT"))
    }

    @Test
    fun anUnknownPermissionIsRejectedWithItsName() {
        val result = PluginManifest.parse(manifest(perms = """["NETWORK:example.com","WRITE_FILES"]"""), 87)
        assertEquals(PluginError.UNKNOWN_PERMISSION, (result as PluginResult.Fail).error)
        assertTrue(result.message.contains("WRITE_FILES"))
    }

    @Test
    fun aPluginRequiringANewerHostSaysWhichVersions() {
        val result = PluginManifest.parse(manifest(minHost = 90), hostVersionCode = 87)
        assertEquals(PluginError.HOST_TOO_OLD, (result as PluginResult.Fail).error)
        assertTrue("要带两个数字：${result.message}", result.message.contains("90"))
        assertTrue(result.message.contains("87"))
    }

    @Test
    fun aWrongSchemaIsItsOwnErrorBecauseFutureFieldsDependOnIt() {
        val result = PluginManifest.parse(manifest(schema = 2), 87)
        assertEquals(PluginError.BAD_SCHEMA, (result as PluginResult.Fail).error)
    }

    @Test
    fun aPluginThatOffersNothingIsRejected() {
        val result = PluginManifest.parse(manifest(caps = "[]"), 87)
        assertEquals(PluginError.NO_CAPABILITY, (result as PluginResult.Fail).error)
    }

    @Test
    fun anEntryClassWithInnerClassOrSlashesIsRejected() {
        // 内部类（`$`）当入口时 newInstance 会失败；`/` 是混淆过的名字，dex 里找不到。
        assertTrue(PluginManifest.parse(manifest(entry = "com.example.Outer\$Inner"), 87) is PluginResult.Fail)
        assertTrue(PluginManifest.parse(manifest(entry = "com/example/Balance"), 87) is PluginResult.Fail)
    }

    @Test
    fun anIdWithSpacesOrSlashesIsRejectedBecauseItBecomesADirectoryName() {
        assertTrue(PluginManifest.parse(manifest(id = "com example"), 87) is PluginResult.Fail)
        assertTrue(PluginManifest.parse(manifest(id = "com/example"), 87) is PluginResult.Fail)
    }

    // ---- zip 体检 ------------------------------------------------------------

    @Test
    fun aZipWithoutManifestIsRejected() {
        val file = File(temp.root, "no-manifest.zip")
        ZipOutputStream(file.outputStream()).use { out ->
            out.putNextEntry(ZipEntry("classes.dex"))
            out.write(ByteArray(8))
            out.closeEntry()
        }
        val result = PluginArchive.inspect(file)
        assertEquals(PluginError.NO_MANIFEST, (result as PluginResult.Fail).error)
    }

    @Test
    fun aZipWithoutDexIsRejectedAndTheMessageExplainsD8() {
        // 这是插件作者最常踩的坑：直接打 jar 进来。文案必须指向 d8。
        val file = zip(entries = listOf("hello.jar" to ByteArray(16)))
        val result = PluginArchive.inspect(file)
        assertEquals(PluginError.NO_DEX, (result as PluginResult.Fail).error)
        assertTrue("要告诉作者怎么做出 dex：${result.message}", result.message.contains("d8"))
    }

    @Test
    fun aTraversalEntryIsRejected() {
        val file = zip(entries = listOf("classes.dex" to ByteArray(8), "../escape.txt" to ByteArray(4)))
        val result = PluginArchive.inspect(file)
        assertEquals(PluginError.UNSAFE_PATH, (result as PluginResult.Fail).error)
    }

    @Test
    fun anOversizedDexIsRejectedBeforeAnythingIsWritten() {
        val file = zip(entries = listOf("classes.dex" to ByteArray(9000)))
        val result = PluginArchive.inspect(file, PluginArchive.Limits(maxDexBytes = 4096))
        assertEquals(PluginError.TOO_BIG, (result as PluginResult.Fail).error)
    }

    @Test
    fun extractWritesFilesUnderTheTargetAndRefusesToEscape() {
        val file = zip(entries = listOf("classes.dex" to ByteArray(16) { 0x11 }))
        val target = File(temp.root, "libs/com.example.balance")
        val result = PluginArchive.extract(file, target)
        assertTrue("$result", result is PluginResult.Ok)
        assertTrue(File(target, "classes.dex").isFile)
        assertTrue(File(target, PluginArchive.MANIFEST).isFile)
    }

    @Test
    fun extractClearsTheTargetSoAReinstallDoesNotLeaveOldDex() {
        val target = File(temp.root, "libs/again")
        target.mkdirs()
        File(target, "stale.dex").writeBytes(ByteArray(4))
        val file = zip(entries = listOf("classes.dex" to ByteArray(8)))
        assertTrue(PluginArchive.extract(file, target) is PluginResult.Ok)
        assertTrue("旧 dex 必须被清掉，否则加载到的是上一版", !File(target, "stale.dex").exists())
    }

    // ---- 登记表 --------------------------------------------------------------

    private fun record(
        id: String = "com.example.balance",
        granted: Set<String> = setOf("NETWORK:example.com"),
        enabled: Boolean = true,
        versionCode: Int = 1,
    ) = PluginRecord(
        id = id,
        name = "余额显示",
        version = "1.0.0",
        versionCode = versionCode,
        entryClass = "com.example.balance.BalancePlugin",
        capabilities = listOf("BALANCE"),
        permissions = listOf("NETWORK:example.com"),
        granted = granted,
        enabled = enabled,
        installedAt = 1L,
        dexPath = "libs/$id",
    )

    /** 从登记表反推 filesDir（`plugins/libs/<id>` 往上三层）。 */
    private fun filesDirOf(registry: PluginRegistry): File =
        registry.dexDir("com.example.balance").parentFile!!.parentFile!!.parentFile!!

    private fun registryWith(vararg records: PluginRecord): PluginRegistry {
        val dir = temp.newFolder("files-${System.nanoTime()}")
        val registry = PluginRegistry(dir)
        for (r in records) {
            // 自愈会过滤掉"dex 目录不存在"的条目，所以单测里要真的建出目录。
            registry.dexDir(r.id).mkdirs()
            registry.upsert(r)
        }
        registry.load()
        return registry
    }

    @Test
    fun aRecordSurvivesAReloadIncludingGrantsAndEnabledFlag() {
        val registry = registryWith(record())
        // 换一个实例重新 load：模拟"应用重启"
        val again = PluginRegistry(filesDirOf(registry)).load()
        val entry = again.find("com.example.balance")
        assertNotNull(entry)
        assertEquals(setOf("NETWORK:example.com"), entry!!.granted)
        assertTrue(entry.enabled)
    }

    @Test
    fun anEntryWhoseDexDirectoryIsGoneIsDroppedOnLoad() {
        val registry = registryWith(record())
        val filesDir = filesDirOf(registry)
        registry.dexDir("com.example.balance").deleteRecursively()
        assertTrue(PluginRegistry(filesDir).load().entries.isEmpty())
    }

    @Test
    fun revokingAPermissionIsVisibleImmediatelyWithoutReloading() {
        // "一键秒切断"的底层要求：门面每次都读登记表，不吃缓存。
        val registry = registryWith(record())
        val gate = PluginGate(registry)
        assertNull(gate.checkId("com.example.balance", "NETWORK:example.com"))
        registry.setGranted("com.example.balance", "NETWORK:example.com", false)
        assertEquals(
            PluginDeny.PERMISSION_MISSING,
            gate.checkId("com.example.balance", "NETWORK:example.com"),
        )
    }

    // ---- 门面 ----------------------------------------------------------------

    @Test
    fun aFailedReadKeepsThePreviousValueAndIsReportedWithAReason() {
        val registry = registryWith(record())
        var now = 1_000_000L
        val gate = PluginGate(registry, clock = { now })
        var fail = false
        val provider = object : com.bigfish.dshpet.plugin.api.BalanceProvider {
            override fun currentBalance() = if (fail) {
                null
            } else {
                com.bigfish.dshpet.plugin.api.Balance(12.5, "CNY", now, "local-demo")
            }
        }
        val first = gate.pullBalance("com.example.balance", provider)
        assertEquals(12.5, (first as PluginResult.Ok).value!!.amount, 0.0001)
        assertEquals("刚拉过，5 分钟内不该再拉", false, gate.shouldPullBalance("com.example.balance"))

        now += PluginTimeouts.MIN_PULL_INTERVAL_MS + 1
        fail = true
        // 插件说"读不到"是一个**带原因的失败**，不是"成功地返回了空"。
        val second = gate.pullBalance("com.example.balance", provider)
        assertTrue("$second", second is PluginResult.Fail)
        assertTrue((second as PluginResult.Fail).message.contains("没给出余额"))
        assertEquals("读不到时保留上一次的值", 12.5, gate.cachedBalance("com.example.balance")!!.amount, 0.0001)
        assertEquals(
            "失败也会更新拉取时间：防止反复戳一个临时故障的插件（这是刻意的）",
            false,
            gate.shouldPullBalance("com.example.balance"),
        )
    }

    @Test
    fun theThrottleIsTheHostsJobNotTheFacades() {
        // 门面只回答"能不能调"，不管"多久一次"：频率控制如果也在这里返回 Fail，
        // 宿主就会把"太频繁"记进失败计数 —— 3 次频率控制把插件自动停用。
        val registry = registryWith(record())
        val gate = PluginGate(registry)
        val provider = object : com.bigfish.dshpet.plugin.api.BalanceProvider {
            override fun currentBalance() = com.bigfish.dshpet.plugin.api.Balance(1.0, "CNY", 1L, "local-demo")
        }
        assertTrue(gate.pullBalance("com.example.balance", provider) is PluginResult.Ok)
        assertTrue("门面自己不节流", gate.pullBalance("com.example.balance", provider) is PluginResult.Ok)
        assertTrue("节流靠 shouldPullBalance 供宿主判断", gate.shouldPullBalance("com.example.balance") != null)
    }

    @Test
    fun aDisabledPluginCannotCallTheFacade() {
        // 余额/喂食是 capability：控制它的是**启用/停用**，不是授权开关。
        // 所以这里用"停用"来证明"门面挡在插件方法前面"，而不是用权限。
        val registry = registryWith(record(enabled = false))
        val gate = PluginGate(registry)
        var called = false
        val provider = object : com.bigfish.dshpet.plugin.api.BalanceProvider {
            override fun currentBalance(): com.bigfish.dshpet.plugin.api.Balance? {
                called = true
                return null
            }
        }
        val result = gate.pullBalance("com.example.balance", provider)
        assertTrue(result is PluginResult.Fail)
        assertTrue("插件被停用后，它的方法根本不该被调用", !called)
    }

    @Test
    fun aThrowingProviderIsReportedNotSwallowed() {
        val registry = registryWith(record())
        val gate = PluginGate(registry)
        val provider = object : com.bigfish.dshpet.plugin.api.BalanceProvider {
            override fun currentBalance(): com.bigfish.dshpet.plugin.api.Balance? =
                throw IllegalStateException("boom")
        }
        val result = gate.pullBalance("com.example.balance", provider)
        assertEquals(PluginError.LOAD_FAILED, (result as PluginResult.Fail).error)
        assertTrue("要归类上报，不许静默：${result.message}", result.message.contains("IllegalStateException"))
    }

    @Test
    fun aStaleBalanceIsFlagged() {
        val registry = registryWith(record())
        var now = 10_000_000L
        val gate = PluginGate(registry, clock = { now })
        val provider = object : com.bigfish.dshpet.plugin.api.BalanceProvider {
            override fun currentBalance() = com.bigfish.dshpet.plugin.api.Balance(1.0, "CNY", now, "local-demo")
        }
        gate.pullBalance("com.example.balance", provider)
        assertTrue(!gate.balanceIsStale("com.example.balance"))
        now += PluginTimeouts.STALE_AFTER_MS + 1000
        assertTrue("超过 15 分钟要标'可能已过期'", gate.balanceIsStale("com.example.balance"))
    }

    @Test
    fun feedNameIsTrimmedAndEmptyBecomesNull() {
        val registry = registryWith(
            record(granted = setOf("NETWORK:other.com")).copy(permissions = listOf("NETWORK:other.com")),
        )
        val gate = PluginGate(registry)
        val controller = object : com.bigfish.dshpet.plugin.api.FeedController {
            override fun nextFood(): String = "  白饭  "
        }
        assertEquals("白饭", (gate.nextFood("com.example.balance", controller) as PluginResult.Ok).value)
        val empty = object : com.bigfish.dshpet.plugin.api.FeedController {
            override fun nextFood(): String = "   "
        }
        assertNull("空白名字等于'现在不喂'", (gate.nextFood("com.example.balance", empty) as PluginResult.Ok).value)
    }

    @Test
    fun aFutureUpdatedAtIsClampedWhenAcceptedSoItCanStillGoStale() {
        val registry = registryWith(record())
        var now = 5_000_000L
        val gate = PluginGate(registry, clock = { now })
        val provider = object : com.bigfish.dshpet.plugin.api.BalanceProvider {
            // 插件把时间写到 1 小时后（时钟错乱或故意）：不钳掉的话永远不会判过期。
            override fun currentBalance() = com.bigfish.dshpet.plugin.api.Balance(
                amount = 3.0,
                currency = "cny",
                updatedAt = now + 60L * 60L * 1000L,
                source = "  local-demo  ",
            )
        }
        val result = gate.pullBalance("com.example.balance", provider)
        val value = (result as PluginResult.Ok).value!!
        assertEquals("未来时间要被钳到当前时间", now, value.updatedAt)
        assertEquals("币种统一大写", "CNY", value.currency)
        assertEquals("来源去掉空白", "local-demo", value.source)
    }

    @Test
    fun aNonFiniteAmountIsRejectedBecauseItWouldBreakEveryComparison() {
        val registry = registryWith(record())
        val gate = PluginGate(registry)
        val nan = object : com.bigfish.dshpet.plugin.api.BalanceProvider {
            override fun currentBalance() = com.bigfish.dshpet.plugin.api.Balance(
                Double.NaN, "CNY", 1L, "local-demo",
            )
        }
        val result = gate.pullBalance("com.example.balance", nan)
        assertTrue("NaN 必须被拒：$result", result is PluginResult.Fail)
        assertNull("坏数据不许进缓存", gate.cachedBalance("com.example.balance"))
    }

    /**
     * 2026-12-05 用户真实导入打回的 bug：**带子目录的插件包一律被判「非法路径」**。
     *
     * 现场：多 dex 包的 zip 里有目录条目 `libs/`（jar/zip 工具都会写），
     * `isSafeEntryName("libs/")` 里 `split('/')` = `["libs", ""]` ⇒ 末段空串 ⇒ 判非法。
     * 3.3.0 那种平铺包没有目录条目，所以此前一直没暴露。
     *
     * 判据：目录条目**按目录对待**（剥掉结尾那一个 `/` 再判各段），
     * 但 `..`/绝对路径/盘符/双斜杠这些真危险形状一个都不能放过。
     */
    @Test
    fun directoryEntriesAreAllowedButRealTraversalStillIsNot() {
        assertTrue("`libs/` 是目录条目，必须放行", PluginArchive.isSafeEntryName("libs/"))
        assertTrue(PluginArchive.isSafeEntryName("libs/classes2.dex"))
        assertTrue(PluginArchive.isSafeEntryName("a/b/c/"))
        assertFalse("目录标记也救不了 `..`", PluginArchive.isSafeEntryName("../"))
        assertFalse(PluginArchive.isSafeEntryName("libs/../evil"))
        assertFalse("双斜杠是畸形包，不是目录标记", PluginArchive.isSafeEntryName("a//b"))
        assertFalse(PluginArchive.isSafeEntryName("a//"))
        assertFalse(PluginArchive.isSafeEntryName("/abs/x"))
        assertFalse(PluginArchive.isSafeEntryName("c:/x"))
        assertFalse("只有一个 `/` 不是合法条目", PluginArchive.isSafeEntryName("/"))
    }

    /**
     * 同上的端到端判据：**含目录条目 + `libs/classes2.dex` 的包必须能体检并解包**。
     *
     * 这是 dsh339「多 dex 递归加载」那一项的配套：加载侧改递归之后，导入侧必须能把
     * `libs/classes2.dex` 落到磁盘上，否则功能等于没做（2026-12-05 用户实测打回）。
     */
    @Test
    fun aMultiDexPackageWithADirectoryEntryImportsAndExtracts() {
        val file = File(temp.root, "multidex.zip")
        ZipOutputStream(file.outputStream()).use { out ->
            out.putNextEntry(ZipEntry(PluginArchive.MANIFEST))
            out.write(manifest().toByteArray(Charsets.UTF_8))
            out.closeEntry()
            out.putNextEntry(ZipEntry("classes.dex"))
            out.write(ByteArray(64) { 0x64 })
            out.closeEntry()
            // 目录条目：zip/jar 工具默认就会写它，正是原来被判非法的那个
            out.putNextEntry(ZipEntry("libs/"))
            out.closeEntry()
            out.putNextEntry(ZipEntry("libs/classes2.dex"))
            out.write(ByteArray(32) { 0x64 })
            out.closeEntry()
        }

        val inspected = PluginArchive.inspect(file)
        assertTrue("体检就得过：$inspected", inspected is PluginResult.Ok)
        val dexNames = (inspected as PluginResult.Ok).value.dexNames
        assertEquals(listOf("classes.dex", "libs/classes2.dex"), dexNames)

        val target = File(temp.root, "out-multidex")
        val extracted = PluginArchive.extract(file, target)
        assertTrue("解包也得过：$extracted", extracted is PluginResult.Ok)
        assertTrue(File(target, "classes.dex").isFile)
        assertTrue("第二个 dex 必须真的落盘", File(target, "libs/classes2.dex").isFile)
    }
}
