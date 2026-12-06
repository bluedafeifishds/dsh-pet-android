package com.bigfish.dshpet.pool

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 两个 JSON 文件的读写：原子写、坏文件留档、缺文件回默认。 */
class InteractionPoolStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun store() = InteractionPoolStore(tmp.root)

    private fun poolWith(idle: List<String>) = InteractionPool.defaults().let {
        it.copy(phrases = it.phrases + (PhraseState.IDLE to PhraseConfig(items = idle.mapIndexed { i, t -> PhraseItem(PoolMigration.deterministicId(t, i), t) })))
    }

    @Test
    fun theTwoFilesAreSeparateOnDisk() {
        val store = store()
        store.write(poolWith(listOf("a")))
        assertTrue(File(tmp.root, InteractionPoolStore.PHRASES_FILE).exists())
        assertTrue(File(tmp.root, InteractionPoolStore.IMAGES_FILE).exists())
        assertEquals(
            setOf(InteractionPoolStore.PHRASES_FILE, InteractionPoolStore.IMAGES_FILE),
            tmp.root.listFiles()!!.map { it.name }.toSet(),
        )
    }

    @Test
    fun readRestoresWhatWasWritten() {
        val store = store()
        store.write(poolWith(listOf("第一句", "第二句")))
        assertEquals(listOf("第一句", "第二句"), store.read().phrasesOf(PhraseState.IDLE).texts)
    }

    @Test
    fun nothingOnDiskMeansDefaults() {
        assertFalse(store().exists())
        assertEquals(InteractionPool.defaults(), store().read())
    }

    @Test
    fun aBrokenFileIsQuarantinedAndTheDefaultsComeBack() {
        val store = store()
        store.write(poolWith(listOf("好台词")))
        // 模拟用户手改坏了文件。
        store.phrasesFile.writeText("{ 这不是 json")
        val loaded = store.read()
        assertEquals(InteractionPool.defaults(), loaded)
        assertTrue("坏文件要留档，不能悄悄吃掉", File(tmp.root, InteractionPoolStore.PHRASES_FILE + ".bad").exists())
        assertTrue(store.exists().not() || File(tmp.root, InteractionPoolStore.PHRASES_FILE).exists())
    }

    @Test
    fun rewritingReplacesInsteadOfAppending() {
        val store = store()
        store.write(poolWith(listOf("旧")))
        store.write(poolWith(listOf("新")))
        assertEquals(listOf("新"), store.read().phrasesOf(PhraseState.IDLE).texts)
    }

    @Test
    fun noTempFileIsLeftBehind() {
        val store = store()
        store.write(poolWith(listOf("a")))
        assertTrue(
            "原子写的临时文件必须被 rename 掉，不能留在目录里",
            tmp.root.listFiles()!!.none { it.name.endsWith(".tmp") },
        )
    }

    @Test
    fun clearRemovesBothFiles() {
        val store = store()
        store.write(poolWith(listOf("a")))
        store.clear()
        assertFalse(store.exists())
        assertTrue(store.read().phrasesOf(PhraseState.IDLE).texts.isEmpty())
    }
}