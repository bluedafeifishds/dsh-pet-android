package com.bigfish.dshpet.plugin

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 设置通道的**数据层**：manifest 里的 `settings` 解析、用户值校验、值存储、登记表的计数。
 *
 * 全是纯 JVM（不碰 Android），所以能真跑文件。
 */
class PluginSettingsSpecTest {

    @get:Rule
    val temp = TemporaryFolder()

    // ---------------------------------------------------------------- manifest 里的 settings

    private fun manifestJson(settings: String?, extra: String = ""): String =
        """{"schema":1,"id":"com.example.balance","name":"余额显示","version":"1.0.0",""" +
            """"versionCode":1,"author":"某某","description":"测试","minHostVersion":87,""" +
            """"entryClass":"com.example.balance.BalancePlugin","capabilities":["BALANCE"],""" +
            """"permissions":[]""" +
            (if (settings == null) "" else ""","settings":$settings""") +
            (if (extra.isEmpty()) "" else ",$extra") + "}"

    private fun parseSettings(settings: String?): PluginResult<PluginManifest> =
        PluginManifest.parse(manifestJson(settings))

    private fun specsOf(settings: String): List<SettingSpec> =
        when (val parsed = parseSettings(settings)) {
            is PluginResult.Ok -> parsed.value.settings
            is PluginResult.Fail -> throw AssertionError("不该失败：${parsed.error} ${parsed.message}")
        }

    private fun failureOf(settings: String): PluginResult.Fail =
        parseSettings(settings) as? PluginResult.Fail
            ?: throw AssertionError("这段 settings 应该被拒收：$settings")

    @Test
    fun aManifestWithoutSettingsDeclaresNone() {
        val parsed = parseSettings(null)
        assertTrue(parsed is PluginResult.Ok)
        assertEquals(emptyList<SettingSpec>(), (parsed as PluginResult.Ok).value.settings)
        // 显式写 null / 空数组也是"没有设置"，不算错。
        assertEquals(emptyList<SettingSpec>(), specsOf("null"))
        assertEquals(emptyList<SettingSpec>(), specsOf("[]"))
    }

    @Test
    fun theFourTypesParseInDeclarationOrder() {
        val specs = specsOf(
            """[
              {"key":"apiKey","type":"secret","label":"接口密钥","hint":"在服务商后台生成","required":true},
              {"key":"model","type":"choice","label":"模型","options":["deepseek-chat","deepseek-reasoner"],"default":"deepseek-chat"},
              {"key":"interval","type":"text","label":"刷新间隔（秒）","default":"300"},
              {"key":"showRaw","type":"switch","label":"显示原始余额","default":"false"}
            ]""",
        )
        assertEquals(listOf("apiKey", "model", "interval", "showRaw"), specs.map { it.key })
        assertEquals(SettingType.SECRET, specs[0].type)
        assertEquals("在服务商后台生成", specs[0].hint)
        assertTrue(specs[0].required)
        assertEquals(SettingType.CHOICE, specs[1].type)
        assertEquals(listOf("deepseek-chat", "deepseek-reasoner"), specs[1].options)
        assertEquals("deepseek-chat", specs[1].default)
        assertEquals(SettingType.TEXT, specs[2].type)
        assertEquals(SettingType.SWITCH, specs[3].type)
    }

    @Test
    fun aManifestWithSettingsSurvivesToJsonRoundTrip() {
        val original = (parseSettings(
            """[{"key":"apiKey","type":"secret","label":"密钥","required":true,"default":"x"}]""",
        ) as PluginResult.Ok).value
        val again = (PluginManifest.parse(com.bigfish.dshpet.pool.Json.write(original.toJson())) as PluginResult.Ok).value
        assertEquals(original.settings, again.settings)
    }

    @Test
    fun tooManySettingsAreRefusedInsteadOfTruncated() {
        val items = (1..(PluginSettingsSpec.MAX_ITEMS + 1)).joinToString(",") {
            """{"key":"k$it","type":"text","label":"第 $it 项"}"""
        }
        val fail = failureOf("[$items]")
        assertEquals(PluginError.BAD_SETTINGS, fail.error)
        assertTrue(fail.message.contains("最多 ${PluginSettingsSpec.MAX_ITEMS} 个"))
    }

    @Test
    fun aBadKeyIsRefusedBecauseThePluginReadsItVerbatim() {
        assertTrue(failureOf("""[{"key":"ApiKey","type":"text","label":"x"}]""").message.contains("key 不合法"))
        assertTrue(failureOf("""[{"key":"a-b","type":"text","label":"x"}]""").message.contains("key 不合法"))
        assertTrue(
            failureOf("""[{"key":"${"a".repeat(33)}","type":"text","label":"x"}]""")
                .message.contains("key 不合法"),
        )
    }

    @Test
    fun aDuplicateKeyIsRefusedBecauseOneOfThemWouldBeUnreadable() {
        val fail = failureOf(
            """[{"key":"same","type":"text","label":"一"},{"key":"same","type":"text","label":"二"}]""",
        )
        assertTrue(fail.message.contains("重复"))
    }

    @Test
    fun anUnknownTypeNamesTheSupportedOnes() {
        val fail = failureOf("""[{"key":"k","type":"slider","label":"x"}]""")
        assertEquals(PluginError.BAD_SETTINGS, fail.error)
        listOf("text", "secret", "choice").forEach { assertTrue(fail.message.contains(it)) }
    }

    @Test
    fun aMissingOrOverlongLabelIsRefused() {
        assertTrue(failureOf("""[{"key":"k","type":"text"}]""").message.contains("缺少标题"))
        val long = "标".repeat(PluginSettingsSpec.MAX_LABEL_LEN + 1)
        assertTrue(failureOf("""[{"key":"k","type":"text","label":"$long"}]""").message.contains("标题太长"))
    }

    @Test
    fun anOverlongHintIsRefused() {
        val long = "说".repeat(PluginSettingsSpec.MAX_HINT_LEN + 1)
        assertTrue(
            failureOf("""[{"key":"k","type":"text","label":"x","hint":"$long"}]""").message.contains("说明太长"),
        )
    }

    @Test
    fun aChoiceNeedsTwoToTwelveOptionsAndADefaultInsideThem() {
        assertTrue(failureOf("""[{"key":"k","type":"choice","label":"x","options":["only"]}]""").message.contains("至少要 2 个"))
        val many = (1..(PluginSettingsSpec.MAX_OPTIONS + 1)).joinToString(",") { "\"o$it\"" }
        assertTrue(
            failureOf("""[{"key":"k","type":"choice","label":"x","options":[$many]}]""").message.contains("候选值太多"),
        )
        assertTrue(
            failureOf("""[{"key":"k","type":"choice","label":"x","options":["a","b"],"default":"c"}]""")
                .message.contains("默认值不在候选里"),
        )
        assertTrue(
            failureOf("""[{"key":"k","type":"text","label":"x","options":["a","b"]}]""")
                .message.contains("不是 choice"),
        )
    }

    @Test
    fun aSwitchDefaultMustBeTheStringTrueOrFalse() {
        assertTrue(
            failureOf("""[{"key":"k","type":"switch","label":"x","default":"yes"}]""").message.contains("true"),
        )
        assertEquals("true", specsOf("""[{"key":"k","type":"switch","label":"x","default":"true"}]""")[0].default)
    }

    // ---------------------------------------------------------------- 用户填的值

    @Test
    fun anOverlongValueIsRefusedNotTruncated() {
        val spec = SettingSpec(key = "k", type = SettingType.TEXT, label = "备注")
        val ok = "a".repeat(PluginSettingsSpec.MAX_VALUE_LEN)
        assertNull(PluginSettingsSpec.checkValue(spec, ok))
        val tooLong = "a".repeat(PluginSettingsSpec.MAX_VALUE_LEN + 1)
        assertTrue(PluginSettingsSpec.checkValue(spec, tooLong)!!.contains("太长"))
    }

    @Test
    fun switchAndChoiceValuesAreCheckedAgainstTheDeclaration() {
        val switch = SettingSpec(key = "s", type = SettingType.SWITCH, label = "开关")
        assertNull(PluginSettingsSpec.checkValue(switch, "true"))
        assertNull(PluginSettingsSpec.checkValue(switch, "false"))
        assertTrue(PluginSettingsSpec.checkValue(switch, "on") != null)

        val choice = SettingSpec(key = "c", type = SettingType.CHOICE, label = "选一个", options = listOf("a", "b"))
        assertNull(PluginSettingsSpec.checkValue(choice, "a"))
        assertTrue(PluginSettingsSpec.checkValue(choice, "z") != null)
    }

    @Test
    fun aRequiredTextOnlyWarnsWhenBlankButNeverBlocksThePlugin() {
        val required = SettingSpec(key = "k", type = SettingType.TEXT, label = "密钥", required = true)
        assertTrue(PluginSettingsSpec.checkValue(required, "  ")!!.contains("还没填"))
        assertNull(PluginSettingsSpec.checkValue(required, "v"))
        // 非必填的空值也是合法值（用户就是想留空）。
        val optional = SettingSpec(key = "k", type = SettingType.TEXT, label = "备注")
        assertNull(PluginSettingsSpec.checkValue(optional, ""))
    }

    // ---------------------------------------------------------------- 值存储

    private fun store(): PluginSettingsStore = PluginSettingsStore(temp.newFolder("files-${System.nanoTime()}"))

    @Test
    fun valuesAreWrittenReadBackAndDeleted() {
        val store = store()
        assertNull(store.write("com.example.balance", mapOf("apiKey" to "sk-1", "model" to "a")))
        assertEquals(mapOf("apiKey" to "sk-1", "model" to "a"), store.read("com.example.balance"))
        assertTrue(store.fileFor("com.example.balance").isFile)

        store.delete("com.example.balance")
        assertEquals(emptyMap<String, String>(), store.read("com.example.balance"))
    }

    @Test
    fun anUnsafePluginIdIsNeitherReadNorWritten() {
        val store = store()
        assertEquals("插件标识不合法，无法保存", store.write("../escape", mapOf("k" to "v")))
        assertEquals(emptyMap<String, String>(), store.read("../escape"))
    }

    @Test
    fun aCorruptOrOversizedFileDegradesToNoSettingsInsteadOfThrowing() {
        val store = store()
        val file = store.fileFor("com.example.balance")
        file.parentFile?.mkdirs()
        file.writeText("{not json", Charsets.UTF_8)
        assertEquals(emptyMap<String, String>(), store.read("com.example.balance"))

        // 超过上限的文件直接当没有（防坏文件把内存吃爆）。
        file.writeText("{\"k\":\"" + "a".repeat(PluginSettingsSpec.MAX_FILE_BYTES) + "\"}", Charsets.UTF_8)
        assertEquals(emptyMap<String, String>(), store.read("com.example.balance"))
    }

    @Test
    fun theLastWriteWinsAndNoTmpFileIsLeftBehind() {
        val store = store()
        store.write("com.example.balance", mapOf("k" to "one"))
        store.write("com.example.balance", mapOf("k" to "two"))
        assertEquals(mapOf("k" to "two"), store.read("com.example.balance"))
        assertEquals(
            listOf("com.example.balance.json"),
            store.fileFor("com.example.balance").parentFile!!.listFiles()!!.map { it.name }.sorted(),
        )
    }

    // ---------------------------------------------------------------- 登记表

    @Test
    fun theSettingsCountRoundTripsAndLegacyRecordsReadAsZero() {
        val dir = temp.newFolder("reg-${System.nanoTime()}")
        val registry = PluginRegistry(dir)
        val record = PluginRecord(
            id = "com.example.balance",
            name = "余额显示",
            version = "1.0.0",
            versionCode = 1,
            entryClass = "com.example.balance.BalancePlugin",
            capabilities = listOf("BALANCE"),
            permissions = emptyList(),
            settingsCount = 3,
        )
        // load() 会自愈"代码目录不在了"的条目，所以先把 libs/<id> 造出来（真机上它由安装包创建）。
        File(dir, "plugins/libs/com.example.balance").mkdirs()
        registry.upsert(record)
        registry.load()
        assertEquals(3, registry.current().find("com.example.balance")!!.settingsCount)

        // 老 plugins.json（没有 settingsCount 这个键）⇒ 0，不许因此丢掉整条记录。
        val legacy = File(dir, "plugins/plugins.json")
        legacy.parentFile?.mkdirs()
        legacy.writeText(
            """{"version":1,"entries":[{"id":"com.example.old","name":"旧插件","version":"0.1",""" +
                """"versionCode":1,"entryClass":"a.B","capabilities":["BALANCE"],"permissions":[]}]}""",
            Charsets.UTF_8,
        )
        File(dir, "plugins/libs/com.example.old").mkdirs()
        val reloaded = PluginRegistry(dir).load()
        assertEquals(0, reloaded.find("com.example.old")!!.settingsCount)
    }
}
