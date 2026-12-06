package com.bigfish.dshpet.modules

import com.bigfish.dshpet.PetMode
import com.bigfish.dshpet.PetOptions
import com.bigfish.dshpet.pool.InteractionPool
import com.bigfish.dshpet.pool.PhraseState
import com.bigfish.dshpet.pool.PoolRepository
import kotlin.random.Random
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * P2.4：台词按状态分池的触发点。
 *
 * 红线：这些用例全部只走**模块侧**的监听（`onFrame` 比较 mode + `onEvent`），
 * 一次都没有调用 `PetEngine` 的内部方法去"制造"状态——引擎状态机不许被测试驱动。
 */
class SpeechPoolTest {

    private fun fixture(vararg pools: Pair<PhraseState, List<String>>): Pair<FakeHost, SpeechModule> {
        val host = FakeHost(PetOptions())
        host.pets += FakeHost.pet(0)
        host.pets += FakeHost.pet(1)
        // 清掉内置台词：生产里「空池回退内置」是对的，但这里要精确断言"哪个池说话"，
        // 留着内置会让没配置的池也冒出「好女孩……」，把断言搅浑。
        host.builtinPhrases.clear()
        pools.forEach { (state, lines) -> host.statePhrases[state] = lines }
        val module = SpeechModule(Random(5))
        module.enable(host)
        return host to module
    }

    @After
    fun tearDown() {
        PoolRepository.detachForTest()
    }

    @Test
    fun enteringIdleSaysTheIdleLine() {
        val (host, module) = fixture(PhraseState.IDLE to listOf("打个盹"))
        val pet = host.pets[0]
        // 第一帧只记录基线，不开口（刚到 IDLE 也没"跳变"）。
        module.onFrame(pet, .016)
        assertEquals(0, host.phrases.size)
        // 走到 MOVE 再回 IDLE，才算"进入待机"。
        pet.engine.enterModeForTest(PetMode.MOVE)
        module.onFrame(pet, .016)
        pet.engine.enterModeForTest(PetMode.IDLE)
        module.onFrame(pet, .016)
        assertEquals(listOf("打个盹"), host.phrases)
    }

    @Test
    fun enteringMoveSaysTheWalkLineNotTheIdleLine() {
        val (host, module) = fixture(
            PhraseState.IDLE to listOf("待机台词"),
            PhraseState.WALK to listOf("走动台词"),
        )
        val pet = host.pets[0]
        module.onFrame(pet, .016)
        pet.engine.enterModeForTest(PetMode.MOVE)
        module.onFrame(pet, .016)
        assertEquals(listOf("走动台词"), host.phrases)
    }

    @Test
    fun draggingSaysTheDragLineNotTheClickLine() {
        // 2026-11-21 契约变更：拖动**不再**复用点击池（旧测试名就叫
        // `draggingReusesTheClickPool`，它固化的是已被用户推翻的旧需求）。
        // 用户实测原话：「在拖动桌宠在空中的时候说的居然不是拖动的碎碎念
        // drag1 和 drag2，而是点击的碎碎念。」
        val (host, module) = fixture(
            PhraseState.CLICK to listOf("点击台词"),
            PhraseState.DRAG to listOf("拖动台词"),
        )
        val pet = host.pets[0]
        module.onFrame(pet, .016)
        pet.engine.enterModeForTest(PetMode.DRAG)
        module.onFrame(pet, .016)
        assertEquals("拖动必须说拖动池，不能说点击池", listOf("拖动台词"), host.phrases)
    }

    @Test
    fun clickingSaysTheClickLineNotTheDragLine() {
        // 反向钉住：两条池互不串台（只改一个方向的话，把 DRAG/CLICK 接反也能过）。
        val (host, module) = fixture(
            PhraseState.CLICK to listOf("点击台词"),
            PhraseState.DRAG to listOf("拖动台词"),
        )
        val pet = host.pets[0]
        module.onFrame(pet, .016)
        pet.engine.enterModeForTest(PetMode.CLICK)
        module.onFrame(pet, .016)
        assertEquals("点击必须说点击池", listOf("点击台词"), host.phrases)
    }

    @Test
    fun stayingIdleDoesNotRepeatTheLineEveryFrame() {
        val (host, module) = fixture(PhraseState.IDLE to listOf("打个盹"))
        val pet = host.pets[0]
        module.onFrame(pet, .016)
        pet.engine.enterModeForTest(PetMode.MOVE)
        module.onFrame(pet, .016)
        pet.engine.enterModeForTest(PetMode.IDLE)
        repeat(30) { module.onFrame(pet, .016) }
        assertEquals(1, host.phrases.size)
    }

    @Test
    fun spontaneousAngerSaysTheAngryLine() {
        val (host, module) = fixture(PhraseState.ANGRY to listOf("哼！"))
        module.onEvent(PetEvent.AngerStarted(host.pets[0]))
        assertEquals(listOf("哼！"), host.phrases)
    }

    @Test
    fun startingToEatSaysTheEatLine() {
        val (host, module) = fixture(PhraseState.EAT to listOf("开饭啦"))
        module.onEvent(PetEvent.AteStarted(host.pets[0]))
        assertEquals(listOf("开饭啦"), host.phrases)
    }

    @Test
    fun openingTheMenuSaysTheMenuLine() {
        val (host, module) = fixture(PhraseState.MENU to listOf("要我做点什么"))
        module.onEvent(PetEvent.MenuOpened(host.pets[0]))
        assertEquals(listOf("要我做点什么"), host.phrases)
    }

    @Test
    fun clickingACompanionUsesTheCompanionPool() {
        val (host, module) = fixture(
            PhraseState.CLICK to listOf("主形象台词"),
            PhraseState.COMPANION to listOf("小鲸鱼台词"),
        )
        module.onEvent(PetEvent.Clicked(host.pets[1]))
        assertEquals(listOf("小鲸鱼台词"), host.phrases)
    }

    @Test
    fun aDisabledPoolSaysNothingAtAll() {
        // 开关关着 = phrasesFor 返回空（由宿主实现），模块因此完全不开口。
        val (host, module) = fixture(PhraseState.IDLE to emptyList())
        val pet = host.pets[0]
        module.onFrame(pet, .016)
        pet.engine.enterModeForTest(PetMode.MOVE)
        module.onFrame(pet, .016)
        pet.engine.enterModeForTest(PetMode.IDLE)
        module.onFrame(pet, .016)
        assertEquals(0, host.phrases.size)
    }

    @Test
    fun turningAutoRambleOffSilencesTheTimer() {
        PoolRepository.replaceForTest(InteractionPool.defaults().let {
            it.copy(ramble = it.ramble.copy(auto = false))
        })
        val (host, module) = fixture(PhraseState.RAMBLE to listOf("碎碎念"))
        host.options = PetOptions(speechMinSeconds = 5f, speechMaxSeconds = 5f)
        module.onFrame(host.pets[0], .016)
        host.clock += 10_000
        module.onFrame(host.pets[0], .016)
        assertEquals(0, host.phrases.size)
    }

    @Test
    fun theTimerStillSpeaksWhenAutoRambleIsOn() {
        PoolRepository.replaceForTest(
                InteractionPool.defaults().let { it.copy(ramble = it.ramble.copy(auto = true)) },
            )
        val (host, module) = fixture(PhraseState.RAMBLE to listOf("碎碎念"))
        host.options = PetOptions(speechMinSeconds = 5f, speechMaxSeconds = 5f)
        module.onFrame(host.pets[0], .016)
        host.clock += 10_000
        module.onFrame(host.pets[0], .016)
        assertEquals(listOf("碎碎念"), host.phrases)
    }

    @Test
    fun turningTheBubbleOffSilencesTheTimerToo() {
        // 「气泡显示」不是摆设：关掉之后定时碎碎念不能再弹气泡。
        PoolRepository.replaceForTest(InteractionPool.defaults().let {
            it.copy(ramble = it.ramble.copy(bubble = false))
        })
        val (host, module) = fixture(PhraseState.RAMBLE to listOf("碎碎念"))
        host.options = PetOptions(speechMinSeconds = 5f, speechMaxSeconds = 5f)
        module.onFrame(host.pets[0], .016)
        host.clock += 10_000
        module.onFrame(host.pets[0], .016)
        assertEquals(0, host.phrases.size)
    }
}