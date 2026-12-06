package com.bigfish.dshpet.pool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 旧数据迁移：`pet.xml` 里那一池台词（`PetOptions.phrases`）搬到三个池。
 *
 * 迁移的三条硬要求：
 * 1. 三个最常用的池都要拿到（点击 / 待机 / 碎碎念）；
 * 2. **不删** `pet.xml` 的原键（留一个版本的后悔药，用户回退版本后台词还在）；
 * 3. 幂等——跑两次结果一样，绝不叠加。
 */
class PoolMigrationTest {

    private val legacy = listOf("好女孩……", "你再戳我")

    @Test
    fun legacyLinesLandInTheThreeCommonPools() {
        val pool = PoolRepository.migrateLegacy(InteractionPool.defaults(), legacy)
        assertEquals(legacy, pool.phrasesOf(PhraseState.CLICK).texts)
        assertEquals(legacy, pool.phrasesOf(PhraseState.IDLE).texts)
        assertEquals(legacy, pool.phrasesOf(PhraseState.RAMBLE).texts)
    }

    @Test
    fun theOtherPoolsStayUntouched() {
        val pool = PoolRepository.migrateLegacy(InteractionPool.defaults(), legacy)
        assertTrue(pool.phrasesOf(PhraseState.WALK).texts.isEmpty())
        assertTrue(pool.phrasesOf(PhraseState.EAT).texts.isEmpty())
        assertTrue(pool.phrasesOf(PhraseState.ANGRY).texts.isEmpty())
        assertTrue(pool.phrasesOf(PhraseState.MENU).texts.isEmpty())
        assertTrue(pool.phrasesOf(PhraseState.WEATHER).texts.isEmpty())
        assertTrue(pool.phrasesOf(PhraseState.COMPANION).texts.isEmpty())
    }

    @Test
    fun runningItTwiceChangesNothing() {
        val once = PoolRepository.migrateLegacy(InteractionPool.defaults(), legacy)
        val twice = PoolRepository.migrateLegacy(once, legacy)
        assertEquals(once, twice)
    }

    @Test
    fun migrationKeepsTheSwitchesAsTheyWere() {
        // 迁移只搬文本，不该顺手把用户关掉的开关打开。
        val closed = InteractionPool.defaults().let {
            it.copy(phrases = it.phrases + (PhraseState.CLICK to PhraseConfig(enabled = false)))
        }
        val migrated = PoolRepository.migrateLegacy(closed, legacy)
        assertEquals(false, migrated.phrasesOf(PhraseState.CLICK).enabled)
        assertEquals(legacy, migrated.phrasesOf(PhraseState.CLICK).texts)
    }

    @Test
    fun anEmptyLegacyPoolIsNotCopied() {
        // 空池由 install 那层拦住（不调用迁移），这里验证函数本身的语义：
        // 传空列表就是把三个池清空，不会留下脏数据。
        val pool = PoolRepository.migrateLegacy(InteractionPool.defaults(), emptyList())
        assertTrue(pool.phrasesOf(PhraseState.CLICK).texts.isEmpty())
    }
}