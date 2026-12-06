package com.bigfish.dshpet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「前台应用感知」的选择编码（`pet.json` 里的单个 String 键）。
 *
 * 这层的价值全在**确定性**上：同一组应用必须永远写成同一个字符串，
 * 否则存档 diff 会脏、`decode(encode(x))` 会依赖插入顺序。
 * 以及一条底线：任何垃圾输入都只能丢条目，绝不能抛。
 */
class WatchedAppsCodecTest {

    private val apps = setOf("com.miHoYo.Yuanshen", "tv.danmaku.bili", "com.example.my_game")

    @Test
    fun `selection round trips through one preference string`() {
        assertEquals("往返必须还原同一个集合", apps, WatchedAppsCodec.decode(WatchedAppsCodec.encode(apps)))
    }

    @Test
    fun `insertion order does not change the encoded bytes`() {
        val a = linkedSetOf("com.z.last", "com.a.first", "com.m.mid")
        val b = linkedSetOf("com.m.mid", "com.z.last", "com.a.first")
        assertEquals("同一集合不同插入顺序必须得到同一字符串", WatchedAppsCodec.encode(a), WatchedAppsCodec.encode(b))
        assertEquals("分号连接、按名字升序", "com.a.first;com.m.mid;com.z.last", WatchedAppsCodec.encode(a))
    }

    @Test
    fun `decode is order independent too`() {
        assertEquals(
            "存档里换个顺序，解出来还是同一个集合",
            WatchedAppsCodec.decode("com.a.first;com.z.last"),
            WatchedAppsCodec.decode("com.z.last;com.a.first"),
        )
    }

    @Test
    fun `duplicates collapse to one entry`() {
        assertEquals("重复包名只留一条", setOf("com.a.a"), WatchedAppsCodec.decode("com.a.a;com.a.a;com.a.a"))
        assertEquals("前后空格要 trim 掉再判重", setOf("com.a.a"), WatchedAppsCodec.decode("  com.a.a  ;com.a.a"))
    }

    @Test
    fun `illegal entries are dropped without hurting the good ones`() {
        val raw = "com.good.one;1bad.app;nodot;com/slash.app;com .space.app;;;" +
            "com.good.two"
        assertEquals(
            "坏一条不许毁全部",
            setOf("com.good.one", "com.good.two"),
            WatchedAppsCodec.decode(raw),
        )
    }

    @Test
    fun `encode also filters illegal entries`() {
        val dirty = setOf("com.ok.app", "", "1bad.app", "nodot", "com/slash.app", "com .space.app")
        assertEquals("非法项不能进存档", "com.ok.app", WatchedAppsCodec.encode(dirty))
    }

    @Test
    fun `overlong names are rejected`() {
        // 形状合法（字母开头、有点、段内只有字母）但长度超过 255
        val tooLong = legalShaped(256)
        val justFits = legalShaped(255)
        assertTrue("正好 255 字符仍然合法", WatchedAppsCodec.isLegalPackage(justFits))
        assertFalse("256 字符必须丢弃", WatchedAppsCodec.isLegalPackage(tooLong))
        assertEquals("超长项不许进存档", emptySet<String>(), WatchedAppsCodec.decode(tooLong))
    }

    @Test
    fun `thirty three apps keep the first thirty two after sorting`() {
        val many = (0 until 33).map { appName(it) }.toSet()
        val encoded = WatchedAppsCodec.encode(many)
        val items = encoded.split(';')
        assertEquals("上限定案是 32", 32, WatchedAppsCodec.MAX_APPS)
        assertEquals("33 个输入只留 32 个", 32, items.size)
        assertEquals("留下的是排序后前 32 个", many.sorted().take(32), items)
    }

    @Test
    fun `decode truncates after sorting rather than taking the input prefix`() {
        // 倒序写入：若按输入顺序截断，留下的会是 p31..p00 里的前 32 个（缺 p31 或多 p32）
        val reversed = (0 until 33).reversed().joinToString(";") { appName(it) }
        val expected = (0 until 32).map { appName(it) }.toSet()
        assertEquals("超长存档也必须按排序截断（确定性，不看输入顺序）", expected, WatchedAppsCodec.decode(reversed))
    }

    @Test
    fun `empty selection round trips as an empty string`() {
        assertEquals("空集编码成空串，不是 null", "", WatchedAppsCodec.encode(emptySet()))
        assertEquals("空集往返", emptySet<String>(), WatchedAppsCodec.decode(WatchedAppsCodec.encode(emptySet())))
    }

    @Test
    fun `null blank and separator only decode to empty`() {
        assertEquals("null ⇒ 空集", emptySet<String>(), WatchedAppsCodec.decode(null))
        assertEquals("空串 ⇒ 空集", emptySet<String>(), WatchedAppsCodec.decode(""))
        assertEquals("纯空白 ⇒ 空集", emptySet<String>(), WatchedAppsCodec.decode("   \t  "))
        assertEquals("只有分隔符 ⇒ 空集", emptySet<String>(), WatchedAppsCodec.decode(";;;"))
        assertEquals("纯垃圾 ⇒ 空集且不抛", emptySet<String>(), WatchedAppsCodec.decode("not a package;;/x/y;1.2"))
    }

    @Test
    fun `legal package names allow underscores and require a dot`() {
        assertTrue("段内下划线合法", WatchedAppsCodec.isLegalPackage("com.example.my_game"))
        assertTrue("两段就够", WatchedAppsCodec.isLegalPackage("a.b"))
        assertTrue("字母开头 + 数字/下划线后缀合法", WatchedAppsCodec.isLegalPackage("com.a1.B2"))
        assertFalse("没有点不是包名", WatchedAppsCodec.isLegalPackage("nodot"))
        assertFalse("首段数字开头不合法", WatchedAppsCodec.isLegalPackage("1com.a"))
        assertFalse("后续段数字开头也不合法", WatchedAppsCodec.isLegalPackage("com.1a"))
        assertFalse("斜杠不合法", WatchedAppsCodec.isLegalPackage("com/slash.app"))
        assertFalse("空格不合法", WatchedAppsCodec.isLegalPackage("com .space.app"))
        assertFalse("末尾点不合法", WatchedAppsCodec.isLegalPackage("com.app."))
        assertFalse("空串不合法", WatchedAppsCodec.isLegalPackage(""))
    }

    /** `com.app.p00` … 补零，保证字典序与下标顺序一致。 */
    private fun appName(i: Int): String = "com.app.p" + i.toString().padStart(2, '0')

    /** 构造一个**形状合法**、长度正好 [length] 的包名：`a.` + 全 a 的单段。 */
    private fun legalShaped(length: Int): String = "a." + "a".repeat(length - 2)
}
