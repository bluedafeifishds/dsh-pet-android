package com.bigfish.dshpet

/**
 * 每形象一份的**运行期资源登记表**（`dsh269` 多形象同屏 · 地基）。
 *
 * ## 为什么需要它
 *
 * 现状里 `catalog` / `frameSource` / `loader` 是**进程级单例**（`PetOverlayService`），
 * 5 只宠物共用一套。多形象之后必须变成"每形象一份、同形象共用"：
 * - **同形象两只必须共用同一个 loader**：帧缓存键是 `clipId#index`、预算 24MB 是 per-loader、
 *   解码线程也是 per-loader（`FrameLoader` 的 KDoc 已写明"换形象缓存整体作废"）。
 *   各建一个 ⇒ 同一批帧存两份、多一条解码线程。
 * - **预算按形象算**：用户 2026-11-22 拍板「24 / 48 / 72 / 96 / **120MB（绝对上限）**」，
 *   即最多 5 个形象 × 24MB。`maxSkins` 到了就不许再建（宁可复用/拒绝，也不许超预算）。
 *
 * 这个类**不碰 Android 类型**：`T` 是泛型（线上是 `FrameLoader`），所以"同形象共用"和
 * "5 个形象 = 120MB"这两条能在 JVM 单测里钉死（见 `SkinRuntimeTest`）。
 *
 * 线程：只在主线程用（服务里所有调用点都在主线程）。
 */
class SkinRuntimeRegistry<T : Any>(
    /** 每个形象一份的预算（帧缓存字节）。 */
    private val perSkinBytes: Long,
    /** 同时最多几个形象（= 用户定的 5 只上限；第 6 个形象不许建）。 */
    val maxSkins: Int = MAX_SKINS,
) {
    companion object {
        /** 用户 2026-11-22 拍板：最多 5 个形象。 */
        const val MAX_SKINS = 5
    }

    private val slots = LinkedHashMap<String?, T>()

    /** 已经建过 loader 的形象（`null` = 内置）。 */
    fun skinCount(): Int = slots.size

    /**
     * 在场的形象都是谁（`null` 显示 `builtin`）。
     *
     * 撞 5 形象上限时的 `Log.e` 必须带上它：否则用户投诉"第 6 只出来是内置的"，
     * 我们只能猜当时是哪些形象占了名额。
     */
    fun inUse(): String = slots.keys.joinToString(",") { it ?: "builtin" }

    /** 已占用的帧预算 = 每个形象 24MB × 形象数。 */
    fun budgetBytes(): Long = perSkinBytes * slots.size

    fun peek(skinId: String?): T? = slots[skinId]

    /**
     * 取这个形象的资源；没有就 [create] 一个。
     *
     * 同一个 [skinId] 第二次调用**必然返回同一个实例**（`===`）——这是"同形象共用 loader"的
     * 唯一保证点，别在别处再建第二个。
     */
    fun getOrCreate(skinId: String?, create: (String?) -> T): T {
        slots[skinId]?.let { return it }
        require(slots.size < maxSkins) {
            "too many skins: ${slots.size} >= $maxSkins (frame budget would exceed ${perSkinBytes * maxSkins} bytes)"
        }
        val created = create(skinId)
        slots[skinId] = created
        return created
    }

    /** 关掉一个形象的资源并释放它的预算；没建过返回 `false`。 */
    fun remove(skinId: String?, close: (T) -> Unit): Boolean {
        val resource = slots.remove(skinId) ?: return false
        close(resource)
        return true
    }

    /**
     * 正常路径用的取法：到顶就**降级复用**，不抛异常。
     *
     * ## 为什么不能让它抛
     *
     * [getOrCreate] 里的 `require` 是**结构性断言**（真被绕过说明有人没走本方法），不是给
     * 正常路径用的。用户将来要做「是否限制分身数量（默认开，关掉可无限召唤）」，那条功能一开，
     * 第 6 个不同形象会真的走到这里 —— 而这条路在"生一只新宠物"的用户操作上，
     * 抛出去就是一次崩溃。宁可复用已有 loader（那只与 [fallbackSkinId] 共用缓存与解码线程，
     * 慢但不崩），也不许崩在生宠物的路上。
     *
     * 复用顺序：`fallbackSkinId`（通常是内置 `null`）→ 登记表里的第一个形象。
     */
    fun getOrCreateCapped(
        skinId: String?,
        fallbackSkinId: String?,
        create: (String?) -> T,
    ): T {
        slots[skinId]?.let { return it }
        if (slots.size >= maxSkins) {
            return slots[fallbackSkinId] ?: slots.values.first()
        }
        val created = create(skinId)
        slots[skinId] = created
        return created
    }

    /** 全部释放（服务销毁时）。 */
    fun clear(close: (T) -> Unit) {
        val all = slots.values.toList()
        slots.clear()
        all.forEach(close)
    }
}

/**
 * "这次换形象要洗哪些宠物"的判据（`dsh269` 立，`dsh286` 改口径）。
 *
 * ## 为什么单独抽出来
 *
 * 旧实现 `applySkin` 会把**全屋**宠物都换成新形象（`PetOverlayService`：`reloadClips(catalog.clips)`
 * + `configure(catalog.unionCrop)` 对 `petMap` 全量遍历）。多形象之后那会把"别只的素材"一起洗掉。
 *
 * ## 口径（dsh286 修正，2026-11-29 真机事故后；dsh295 补一条，2026-12-02）
 *
 * 判据**不是**"这只当前用的就是正在离开的那个形象"，而是**"用户有没有显式选过这只的形象"**：
 * 前者有个致命副作用——"跟随"把分身的 skinId 改成新形象后，下一次落盘就把这个跟随值
 * 当成了用户选择。真机实测链：母宠切白厄 ⇒ 两只内置分身一起被洗成白厄 ⇒ 切回内置
 * ⇒ 用户原来的 `2=白厄` 永久丢失。
 *
 * **dsh295（用户 2026-12-02）**：「召唤的分身形象若是当前使用的主形象，则切换形象的时候会自动
 * 切换过去（分身也会同步变成切换过去的形象）」。所以「选成母宠当前形象」**也算一次显式选择**
 * （`explicitSkins` 里照样记一笔），不再等价于"跟随"；判据本身（下表）一个字没改。
 *
 * | 分身 | 行为 |
 * |---|---|
 * | 用户显式选过形象（`explicitSkins` 里有它，**含选成母宠当前形象**） | **不跟**，母宠换了它不变 |
 * | 没选过（表里压根没有它 = 跟随母宠） | **跟着换**，且跟随值**不写回**显式表 |
 *
 * 「表里没有它」只来自三种情况：老存档没这条、从没召唤过、`exitCompanion` 删过它的记录。
 *
 * 母宠自己（`petId == 0`）永远跟随 —— 它就是被换的那只。
 */
object SkinScope {
    /**
     * 这只宠物要不要跟着一次母宠换形象一起重洗。
     *
     * @param explicitlyChosen 用户是否显式给这只选过形象（`explicitSkins.containsKey(id)`）。
     */
    fun follows(petId: Int, explicitlyChosen: Boolean): Boolean =
        petId == 0 || !explicitlyChosen
}

/**
 * 一个形象的**运行期资源包**（`dsh282` · C1）：`catalog` + `frameSource` + `loader` 三者绑在一起。
 *
 * ## 为什么要有这个包
 *
 * 改造前它们是 `PetOverlayService` 的三个进程级单例：`catalog`/`frameSource` 是字段、`loader`
 * 靠 `loaders.peek(activeSkinId)` 取。多形象之后必须"每形象一份、同形象共用"，而三者的
 * **生命周期必须一致**（换形象时同进同退、卸载时一起释放）—— 分开存就会出现
 * "catalog 换了、loader 还指着旧目录"这类事故。
 *
 * 泛型 `C/S/L` 让这个包**不碰 Android 类型**：线上是
 * `SkinRuntime<AssetCatalog, FrameSource, FrameLoader>`，JVM 单测用 `String` 冒充即可钉死
 * "同形象两只拿到同一个实例（`===`）"。
 *
 * 线程：与 [SkinRuntimeRegistry] 一致，只在主线程用。
 */
class SkinRuntime<out C, out S, out L>(
    /** `null` = 内置。 */
    val id: String?,
    val catalog: C,
    val source: S,
    val loader: L,
)

