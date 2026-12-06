package com.bigfish.dshpet.reset

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 顺序红线：**拆除 → 删 → 重建设置 → 重启**。
 *
 * 为什么单独一个测试文件：这里的顺序不是风格问题，是数据安全问题 ——
 * - 先删后拆：`onDestroy` 会把旧位置写回刚清空的 `pet.json`（幽灵设置复活）；
 * - 先删后重建设置：`AtomicJsonBackend` 会用 `dataDir/shared_prefs/pet.xml` 把旧设置迁回来；
 * - 重启早了：服务会拿旧缓存建窗口，用户看到删了一半的旧形象。
 */
class AppResetOrderTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun teardownHappensBeforeAnyDeleteAndRestartIsLast() = runBlocking {
        val events = mutableListOf<String>()
        File(tmp.root, "settings").mkdirs()
        File(tmp.root, "characters/abc").mkdirs()
        File(tmp.root, "config").mkdirs()

        val hooks = object : AppReset.Hooks {
            override suspend fun teardown(): Boolean {
                events.add("teardown")
                return true
            }

            override suspend fun resetSettings() {
                events.add("settings")
            }

            override suspend fun reloadStores() {
                events.add("reload")
            }

            override suspend fun restart() {
                events.add("restart")
            }
        }

        AppReset.execute(
            filesDir = tmp.root,
            wasRunning = true,
            hooks = hooks,
            journal = AppResetJournal(File(tmp.root, ResetPlan.JOURNAL)),
            deleter = { file -> events.add("delete:${file.name}"); file.deleteRecursively() },
        )

        assertEquals("先拆除", "teardown", events.first())
        assertEquals("最后重启", "restart", events.last())
        assertEquals("重建设置恰一次", 1, events.count { it == "settings" })
        assertTrue("重建设置必须在所有删除之后", events.indexOf("settings") > events.indexOfLast { it.startsWith("delete:") })
        assertTrue("重载单例在设置重建之后", events.indexOf("reload") > events.indexOf("settings"))
    }

    /**
     * 池子恢复的顺序：先 `switchTo(null)`、再 `reset()`。
     *
     * 这不是风格要求：`reset()` 写的是"当前形象"那份配置；重置前若在用第三方形象，
     * 那份目录刚被删，先 reset 会把它重建出来（残留），内置默认池却没重建。
     * 用 lambda 注入是为了让这条顺序在 JVM 上可断言——删掉 switchTo 这里就红。
     */
    @Test
    fun restoreBuiltinPoolSwitchesBeforeReset() {
        val calls = mutableListOf<String>()
        AppReset.restoreBuiltinPool(
            switchTo = { id -> calls.add("switch:$id") },
            reset = { calls.add("reset") },
        )

        assertEquals("必须先切回内置（null）再 reset", listOf("switch:null", "reset"), calls)
    }

    @Test
    fun deleteOrderIsTheWhitelistOrderSoTheJournalReadsSensibly() = runBlocking {
        val deleted = mutableListOf<String>()
        File(tmp.root, "settings").mkdirs()
        File(tmp.root, "characters").mkdirs()
        File(tmp.root, "config").mkdirs()
        // dsh339：清单会过滤 0 字节项（空目录不以「0 B」出现），所以夹具必须给每项放 1 字节，
        // 否则 selectableKeys 为空 ⇒ 没有可执行的全选。真实设备上这几项不会真的是空的。
        listOf("settings/pet.json", "characters/a.bin", "config/c.json").forEach {
            File(tmp.root, it).writeBytes(ByteArray(1))
        }
        val expected = ResetPlan.targets(tmp.root).map { it.key }

        AppReset.execute(
            filesDir = tmp.root,
            wasRunning = false,
            hooks = object : AppReset.Hooks {
                override suspend fun teardown() = true
                override suspend fun resetSettings() = Unit
                override suspend fun reloadStores() = Unit
                override suspend fun restart() = Unit
            },
            journal = AppResetJournal(File(tmp.root, ResetPlan.JOURNAL)),
            deleter = { file -> deleted.add(file.name); file.deleteRecursively() },
        )

        assertEquals("删除顺序 = ResetPlan.targets 的顺序（清单顺序就是界面上给人看的顺序）", expected, deleted)
        assertEquals("settings", deleted.first())
    }
}
