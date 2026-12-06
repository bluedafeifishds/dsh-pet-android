package com.bigfish.dshpet

/**
 * Companion pets are stored as normalized positions in one preference string
 * ("x,y;x,y"), so the private phone store stays flat and migratable.
 */
object CompanionCodec {
    /** Mother plus four companions; every one is an independent overlay window. */
    const val MAX_COMPANIONS = 4

    /** New companions are drawn smaller than the mother, as baby whales. */
    const val COMPANION_SCALE = .75

    fun encode(layout: List<Pair<Double, Double>>): String = layout.take(MAX_COMPANIONS)
        .joinToString(";") {
            "${it.first.takeIf(Double::isFinite)?.coerceIn(0.0, 1.0) ?: 0.0}," +
                "${it.second.takeIf(Double::isFinite)?.coerceIn(0.0, 1.0) ?: 0.0}"
        }

    fun decode(text: String?): List<Pair<Double, Double>> {
        if (text.isNullOrBlank()) return emptyList()
        val layout = ArrayList<Pair<Double, Double>>(MAX_COMPANIONS)
        for (entry in text.split(';')) {
            val parts = entry.split(',')
            if (parts.size != 2) continue
            val x = parts[0].trim().toDoubleOrNull() ?: continue
            val y = parts[1].trim().toDoubleOrNull() ?: continue
            if (!x.isFinite() || !y.isFinite()) continue
            layout += x.coerceIn(0.0, 1.0) to y.coerceIn(0.0, 1.0)
            if (layout.size == MAX_COMPANIONS) break
        }
        return layout
    }

    /** Desktop `_spawn_sprite_pos`: body right edge plus 24 source pixels per sibling. */
    fun spawnOffset(index: Int) = 24.0 * index.coerceAtLeast(1)
}

/**
 * 每只分身用哪个形象（`dsh274` 3-1 持久化）。
 *
 * ## 为什么需要单独一层
 *
 * `skinId` 在运行期挂在 `PetHandle` 上，但重启后 `petMap` 会重建 —— 不存盘就等于
 * "重启后所有分身变回母宠形象"（肉眼可见的缺陷）。存在 `settings/pet.json`
 * （`PetPreferences`，沿用既有原子 JSON 后端），**不新开文件**。
 *
 * ## 存档形态（dsh286 改口径：**只记用户显式选过的**）
 *
 * `"'1=self.baie.q;2=builtin'"`：`petId=skinId`，`builtin` = 内置（真正的 skinId 是 `null`）。
 * **表里没有这条 = 跟随母宠**（母宠换形象时它跟着换，且不写回本表）。
 * 解析**必须宽容**：坏条目跳过而不是整份丢弃（本项目「字段不许静默丢」的反面是
 * "坏一条不许毁全部"），全部坏掉时返回空表 ⇒ 上层按 M2 从母宠继承（升级前的老存档也是这条路）。
 *
 * ## 为什么改成"只记显式"（2026-11-29 真机事故）
 *
 * 旧实现每次落盘都把**全部分身当前 skinId**写回去。母宠换形象时 `follows` 会把
 * "当初和母宠同形象"的分身一起洗成新形象，紧接着那次落盘就把**洗过的值当成了用户显式选择**——
 * 一次多形象实验就永久吃掉用户原来那条 `2=白厄`。改成只写显式选择后，跟随产生的值不落盘，
 * 母宠换回原形象时它们自然跟着回来。
 *
 * **老存档兼容**：现在这种"每只都记"的老数据，读出来一律按显式处理（用户的选择不动），
 * 代价是升级后那些分身不再自动跟随母宠——这比"再吃一次选择"安全，符合用户 2026-11-29 的裁决。
 */
object CompanionSkins {
    /** 存档里代表"内置形象"的哨兵（与 `MenuCommand.BUILTIN_SKIN` 同一个字符串）。 */
    const val BUILTIN = "builtin"

    fun encode(byId: Map<Int, String?>): String =
        byId.toSortedMap().entries.joinToString(";") { (id, skinId) ->
            "$id=${skinId ?: BUILTIN}"
        }

    /** 解存档；坏条目直接跳过（不抛、不整份作废）。 */
    fun decode(text: String?): Map<Int, String?> {
        if (text.isNullOrBlank()) return emptyMap()
        val out = LinkedHashMap<Int, String?>()
        for (entry in text.split(';')) {
            val eq = entry.indexOf('=')
            if (eq <= 0) continue
            val id = entry.substring(0, eq).trim().toIntOrNull() ?: continue
            if (id < 0 || id > CompanionCodec.MAX_COMPANIONS) continue
            val raw = entry.substring(eq + 1).trim()
            out[id] = if (raw.isEmpty() || raw == BUILTIN) null else raw
        }
        return out
    }

    /**
     * 这只分身该用哪个形象：存档里有就用存档，没有就 **M2 继承母宠**。
     *
     * 老存档（没有这个字段）天然落到 `?: motherSkin` ⇒ 升级前后画面不变。
     */
    fun resolve(saved: Map<Int, String?>, petId: Int, motherSkin: String?): String? =
        // 必须 containsKey 判："显式存成内置（null）"和"没有存档"是两回事，
        // 用 `saved[petId] ?: motherSkin` 会把"选了内置"又拽回母宠形象。
        if (saved.containsKey(petId)) saved[petId] else motherSkin

    /**
     * 形象被删掉/停用时的回落：**回落到母宠当前形象**，不是内置。
     *
     * `exists` 是当前仍然可选的形象 id 集合（`null` 表示内置永远可用）。调用方负责 `Log.w`。
     */
    fun reconcile(skinId: String?, exists: Set<String?>, motherSkin: String?): String? =
        if (skinId != null && skinId !in exists) motherSkin else skinId
}