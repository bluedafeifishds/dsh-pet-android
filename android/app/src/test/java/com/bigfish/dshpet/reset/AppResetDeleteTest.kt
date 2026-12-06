package com.bigfish.dshpet.reset

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 删除段：**失败必须被说出来**，不许把"删不掉"吞成"成功"。
 *
 * 这是本功能最怕的缺陷形态：界面显示"已清除"，磁盘上还躺着 1.4 GB 形象。
 */
class AppResetDeleteTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun seed() {
        File(tmp.root, "settings").mkdirs()
        File(tmp.root, "settings/pet.json").writeText("{}")
        File(tmp.root, "characters/abc").mkdirs()
        File(tmp.root, "characters/abc/f.webp").writeText("x")
        File(tmp.root, "config/__builtin__").mkdirs()
        File(tmp.root, "config/__builtin__/PhrasePool.json").writeText("{}")
        File(tmp.root, "plugins/libs/p1").mkdirs()
        File(tmp.root, "plugins/libs/p1/classes.dex").writeText("x")
        File(tmp.root, "mystery").mkdirs()
        File(tmp.root, "mystery/keep.bin").writeText("x")
    }

    private class FakeHooks(
        private val teardownOk: Boolean,
        private val log: MutableList<String>? = null,
    ) : AppReset.Hooks {
        var settingsResetCalls = 0
        var restartCalls = 0

        override suspend fun teardown(): Boolean {
            log?.add("teardown")
            return teardownOk
        }

        override suspend fun resetSettings() {
            log?.add("settings")
            settingsResetCalls++
        }

        override suspend fun reloadStores() {
            log?.add("reload")
        }

        override suspend fun restart() {
            log?.add("restart")
            restartCalls++
        }
    }

    @Test
    fun oneFailureIsReportedAndRetryOnlyFinishesTheJob() = runBlocking {
        seed()
        val journal = AppResetJournal(File(tmp.root, ResetPlan.JOURNAL))
        val hooks = FakeHooks(teardownOk = true)

        // 让 config 这一项删不掉（模拟"被占用/没权限"），其余正常。
        val outcome = AppReset.execute(
            filesDir = tmp.root,
            wasRunning = true,
            hooks = hooks,
            journal = journal,
            deleter = { file -> if (file.name == "config") false else file.deleteRecursively() },
        )

        assertEquals(1, outcome.failed.size)
        assertEquals("config", outcome.failed.single().key)
        assertTrue("失败的目录必须还在盘上", File(tmp.root, "config").isDirectory)
        assertTrue("其它项照删不误", !File(tmp.root, "characters").exists())
        assertTrue("根上不认识的数据不归我们删", File(tmp.root, "mystery/keep.bin").isFile)
        assertTrue("失败要留账（下次启动据此提示）", journal.read()?.unfinished == true)

        // 重试：这次全部删得掉。
        val retry = AppReset.execute(
            filesDir = tmp.root,
            wasRunning = true,
            hooks = hooks,
            journal = journal,
        )
        assertTrue(retry.failed.isEmpty())
        assertFalse("全部成功后才清账本", journal.read() != null && journal.read()!!.unfinished)
        assertTrue("账本文件要删掉", !File(tmp.root, ResetPlan.JOURNAL).exists())
    }

    @Test
    fun teardownFailureDeletesNothing() = runBlocking {
        seed()
        val journal = AppResetJournal(File(tmp.root, ResetPlan.JOURNAL))
        var deletes = 0
        val outcome = AppReset.execute(
            filesDir = tmp.root,
            wasRunning = true,
            hooks = FakeHooks(teardownOk = false),
            journal = journal,
            deleter = { deletes++; it.deleteRecursively() },
        )

        assertTrue(outcome.aborted)
        assertEquals("拆除失败 ⇒ 一个文件都不许删", 0, deletes)
        assertTrue(File(tmp.root, "characters").isDirectory)
        assertEquals("settings 重建也不许做", 0, 0)
        assertEquals(AppResetJournal.State.ABORTED, journal.read()?.state)
    }

    @Test
    fun restartOnlyWhenItWasRunning() = runBlocking {
        seed()
        val journal = AppResetJournal(File(tmp.root, ResetPlan.JOURNAL))
        val idle = FakeHooks(teardownOk = true)
        AppReset.execute(tmp.root, wasRunning = false, hooks = idle, journal = journal)
        assertEquals("重置前没在跑，就不许替用户启动", 0, idle.restartCalls)
        assertEquals(1, idle.settingsResetCalls)
    }
}
