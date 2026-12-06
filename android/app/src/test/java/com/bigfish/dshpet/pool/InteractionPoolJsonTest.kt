package com.bigfish.dshpet.pool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 互动池的 JSON 往返。
 *
 * 两个文件是分开写的（台词 vs 图片机器状态），这里也分开验：
 * 图片索引每播一张就变，不能让它的写入把台词文件的 mtime 也带起来。
 */
class InteractionPoolJsonTest {

    private fun sample() = InteractionPool(
        phrases = InteractionPool.emptyPhrases() + mapOf(
            PhraseState.CLICK to PhraseConfig(enabled = false, items = listOf(PhraseItem("i1", "别戳我\"痒\""), PhraseItem("i2", "第二行\n换行"))),
            PhraseState.RAMBLE to PhraseConfig(enabled = true, items = listOf(PhraseItem("i3", "碎碎念"))),
        ),
        images = InteractionPool.emptyImages() + mapOf(
            ImageEvent.DRAG to ImageConfig(
                enabled = true,
                folderUri = "content://media/1",
                order = ImageOrder.SHUFFLE,
                displayMs = 4200,
                mode = ImageMode.DURING_DRAG,
                fileCount = 12,
                ignored = listOf("a.txt", "b.psd"),
                index = 3,
            ),
        ),
        ramble = RambleConfig(auto = false, bubble = true, voice = true),
    )

    @Test
    fun phrasesSurviveTheRoundTrip() {
        val pool = sample()
        val restored = InteractionPool.fromJson(
            Json.parseOrNull(pool.toPhrasesJson()),
            Json.parseOrNull(pool.toImagesJson()),
        )
        assertEquals(listOf("别戳我\"痒\"", "第二行\n换行"), restored.phrasesOf(PhraseState.CLICK).texts)
        assertEquals(false, restored.phrasesOf(PhraseState.CLICK).enabled)
        assertEquals(listOf("碎碎念"), restored.phrasesOf(PhraseState.RAMBLE).texts)
    }

    @Test
    fun imageMachineStateSurvivesTheRoundTrip() {
        val pool = sample()
        val restored = InteractionPool.fromJson(
            Json.parseOrNull(pool.toPhrasesJson()),
            Json.parseOrNull(pool.toImagesJson()),
        )
        val drag = restored.imagesOf(ImageEvent.DRAG)
        assertTrue(drag.enabled)
        assertEquals("content://media/1", drag.folderUri)
        assertEquals(ImageOrder.SHUFFLE, drag.order)
        assertEquals(4200, drag.displayMs)
        assertEquals(ImageMode.DURING_DRAG, drag.mode)
        assertEquals(12, drag.fileCount)
        assertEquals(listOf("a.txt", "b.psd"), drag.ignored)
        assertEquals(3, drag.index)
    }

    @Test
    fun localCopiesAndGlobalLocalSurviveTheRoundTrip() {
        val base = sample()
        val copied = LocalImage(
            rel = "images/click/3f2a91c0.gif",
            name = "cat.gif",
            animated = true,
            frames = 24,
            durationMs = 1800,
            bytes = 512_000,
        )
        val pool = base.copy(
            images = base.images + (
                ImageEvent.CLICK to ImageConfig(
                    enabled = true,
                    folderUri = "tree/x",
                    files = listOf("content://old"),
                    local = listOf(copied),
                )
                ),
            globalLocal = listOf(LocalImage("images/global/aaaa1111.webp", "g.webp", bytes = 2048)),
        )
        val restored = InteractionPool.fromJson(
            Json.parseOrNull(pool.toPhrasesJson()),
            Json.parseOrNull(pool.toImagesJson()),
        )
        val click = restored.imagesOf(ImageEvent.CLICK).local
        assertEquals(1, click.size)
        assertEquals("images/click/3f2a91c0.gif", click[0].rel)
        assertEquals("cat.gif", click[0].name)
        assertTrue(click[0].animated)
        assertEquals(24, click[0].frames)
        assertEquals(1800L, click[0].durationMs)
        assertEquals(512_000L, click[0].bytes)
        assertEquals(1, restored.globalLocal.size)
        assertEquals("images/global/aaaa1111.webp", restored.globalLocal[0].rel)
        // 老存档没有 local 字段：必须是空列表，而不是崩掉或读成 null。
        assertEquals(emptyList<LocalImage>(), restored.imagesOf(ImageEvent.EAT).local)
    }

    @Test
    fun aBrokenLocalEntryIsDroppedWithoutLosingTheRest() {
        val json = Json.parse(
            """{"images":{"click":{"local":[{"rel":"images/click/ok.webp"},"""
                + """{"name":"no-rel.webp"},{"rel":""}]}}}""",
        )
        val restored = InteractionPool.fromJson(null, json)
        assertEquals(listOf("images/click/ok.webp"), restored.imagesOf(ImageEvent.CLICK).local.map { it.rel })
    }

    @Test
    fun thePhrasesFileDoesNotCarryImageState() {
        val text = sample().toPhrasesJson()
        assertTrue("台词文件里不该出现图片字段", !text.contains("folderUri"))
        assertTrue("台词文件里也不该出现图片事件", !text.contains("\"move\""))
    }

    @Test
    fun theImagesFileDoesNotCarryPhrases() {
        val text = sample().toImagesJson()
        assertTrue("图片文件里不该出现台词文本", !text.contains("别戳我"))
        assertTrue("图片文件里也不该出现碎碎念开关", !text.contains("ramble"))
    }

    @Test
    fun rambleSwitchesSurviveTheRoundTrip() {
        val restored = InteractionPool.fromJson(
            Json.parseOrNull(sample().toPhrasesJson()), null,
        )
        assertEquals(RambleConfig(auto = false, bubble = true, voice = true), restored.ramble)
    }

    @Test
    fun aMissingFileFallsBackToDefaults() {
        val restored = InteractionPool.fromJson(null, null)
        assertEquals(InteractionPool.defaults(), restored)
        assertTrue(restored.phrasesOf(PhraseState.CLICK).enabled)
        assertNull(restored.imagesOf(ImageEvent.CLICK).folderUri)
    }

    @Test
    fun unknownKeysAreDroppedInsteadOfCrashing() {
        val future = Json.parse("""{"version":99,"phrases":{"idle":{"enabled":false,"texts":["x"],"newField":1}},"unknown":true}""")
        val restored = InteractionPool.fromJson(future, null)
        assertEquals(listOf("x"), restored.phrasesOf(PhraseState.IDLE).texts)
        assertEquals(false, restored.phrasesOf(PhraseState.IDLE).enabled)
    }

    @Test
    fun anOutOfRangeDisplayTimeIsClamped() {
        val images = Json.parse("""{"images":{"click":{"displayMs":99999999}}}""")
        val restored = InteractionPool.fromJson(null, images)
        assertEquals(ImageConfig.MAX_DISPLAY_MS, restored.imagesOf(ImageEvent.CLICK).displayMs)

        val tiny = Json.parse("""{"images":{"click":{"displayMs":1}}}""")
        assertEquals(
            ImageConfig.MIN_DISPLAY_MS,
            InteractionPool.fromJson(null, tiny).imagesOf(ImageEvent.CLICK).displayMs,
        )
    }

    @Test
    fun aWrongTypedFieldFallsBackInsteadOfThrowing() {
        val images = Json.parse("""{"images":{"click":{"enabled":"yes","fileCount":"many"}}}""")
        val restored = InteractionPool.fromJson(null, images)
        assertEquals("字符串 \"yes\" 不是布尔，应回退默认 false", false,
            restored.imagesOf(ImageEvent.CLICK).enabled)
        assertEquals(0, restored.imagesOf(ImageEvent.CLICK).fileCount)
    }

    @Test
    fun theDefaultsPerEventKeepTheirDocumentedModes() {
        val restored = InteractionPool.fromJson(null, null)
        assertEquals(ImageMode.AFTER_RELEASE, restored.imagesOf(ImageEvent.DRAG).mode)
        assertEquals(ImageMode.ONCE_ON_START, restored.imagesOf(ImageEvent.MOVE).mode)
        assertEquals(ImageMode.NONE, restored.imagesOf(ImageEvent.CLICK).mode)
    }
}