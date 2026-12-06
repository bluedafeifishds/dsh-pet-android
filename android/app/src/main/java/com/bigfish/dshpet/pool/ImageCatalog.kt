package com.bigfish.dshpet.pool

import kotlin.random.Random

/**
 * 目录里的一项。**故意不依赖 Android 类型**（不出现 `Uri`/`Cursor`）：
 * 枚举结果要能在 JVM 单测里构造，否则「哪些算图片、超上限怎么截断、非图片怎么记」
 * 这些唯一有逻辑的地方就变成了只能靠真机碰运气。
 */
data class DocumentEntry(
    val uri: String,
    val name: String,
    /** provider 给的 MIME；有些 provider 返回 null，只能靠扩展名兜底。 */
    val mimeType: String? = null,
)

/** 一次枚举的结果。 */
data class ImageScan(
    val images: List<DocumentEntry> = emptyList(),
    /** 被忽略的非图片文件名。用**名字**不用 uri：给用户看的提示要能读。 */
    val ignored: List<String> = emptyList(),
    /** 图片超过上限，只留下了前 [images] 张。 */
    val truncated: Boolean = false,
) {
    val fileCount: Int get() = images.size
}

/**
 * 图片目录的**纯逻辑**：过滤、排序、截断、去重。
 *
 * 为什么不直接 `resolver.query` 完就用：
 * ①同一个目录里可能有 `.nomedia`、缩略图、`.webp.tmp` 之类，必须筛掉并让用户看见「忽略了几个」；
 * ②上限 200（`ImageConfig.MAX_FILES`）是防 OOM 的第一道闸，必须在**枚举阶段**就截断，
 *   不能等 Coil 解码时才发现——那时候内存已经进去了；
 * ③排序必须稳定，否则 SEQUENCE 模式下每次重启看到的「第一张」都不一样。
 *
 * 真机验证口径：选一个混有非图片文件的目录，dump 里 `fileCount` 应等于图片数、
 * `ignored` 应等于非图片数，两者之和 ≤ 目录文件总数（子目录不计入）。
 */
object ImageCatalog {
    /** 扩展名兜底表：只用于 provider 不给 MIME 的情况，长度控制在常见图片类型。 */
    private val IMAGE_EXTS = setOf(
        "png", "jpg", "jpeg", "webp", "gif", "bmp", "heic", "heif", "avif",
    )

    /**
     * 把一份目录条目变成「可用图片 + 被忽略项」。
     *
     * @param limit 最多保留多少张，默认 [ImageConfig.MAX_FILES]。
     */
    fun scan(entries: List<DocumentEntry>, limit: Int = ImageConfig.MAX_FILES): ImageScan {
        val cap = limit.coerceAtLeast(1)
        val images = ArrayList<DocumentEntry>(minOf(entries.size, cap))
        val ignored = ArrayList<String>()
        val seen = HashSet<String>(entries.size)
        var truncated = false
        for (entry in entries) {
            // 同名同 uri 的重复项（某些 provider 会把同一个文件列两次）只留一份。
            if (!seen.add(entry.uri)) continue
            if (!isImage(entry)) {
                ignored += entry.name
                continue
            }
            if (images.size >= cap) {
                truncated = true
                break
            }
            images += entry
        }
        // 稳定顺序：按名字排，名字相同再按 uri。SEQUENCE 模式依赖这个稳定性。
        images.sortWith(compareBy({ it.name.lowercase() }, { it.uri }))
        ignored.sort()
        return ImageScan(images = images, ignored = ignored, truncated = truncated)
    }

    /**
     * 是不是图片。
     *
     * 先信 MIME（以 `image/` 开头），再退到扩展名：部分 `DocumentsProvider`（尤其是第三方网盘、
     * 老版本 otg 挂载）会返回 `application/octet-stream` 或不给 MIME，只按 MIME 判
     * 会把整库图片全判成非图片，UI 上就是「选完文件夹显示 0 张」。
     */
    fun isImage(entry: DocumentEntry): Boolean {
        val mime = entry.mimeType?.trim()?.lowercase()
        if (!mime.isNullOrEmpty() && mime.startsWith("image/")) return true
        val ext = entry.name.substringAfterLast('.', "").lowercase()
        return ext in IMAGE_EXTS
    }

    /**
     * 把扫描结果写回配置。
     *
     * 单独抽出来是因为「换目录」和「重新扫描」两条路都要写同样的字段，
     * 而 `index` 必须归 0（游标指向的旧列表已经不存在了）。
     *
     * 不叫 `apply`：那是 Kotlin 标准库的扩展函数，`ImageCatalog.apply(...)` 会被解析成
     * `T.apply { }`（`ImageCatalog` 自己就是 `T`），参数类型对不上，编译报
     * 「期望 Function1<ImageCatalog, Unit>」，跟真正的意图毫无关系。
     */
    fun withScan(config: ImageConfig, scan: ImageScan): ImageConfig = config.copy(
        fileCount = scan.fileCount,
        files = scan.images.map { it.uri },
        ignored = scan.ignored,
        index = 0,
    )

    /** 一次挑图的结果：真正要显示的 uri（可能为 null）+ 写回配置的新游标。 */
    data class Pick(val uri: String?, val nextIndex: Int)

    /**
     * 按顺序策略挑一张图。**纯函数**（随机源注入），所以 SEQUENCE 的环绕、
     * SHUFFLE 的不越界、空列表不出 `IndexOutOfBounds` 都能在 JVM 单测里钉死。
     *
     * SEQUENCE：按 [index] 取模环绕 —— 走到底再从头，用户可预期。
     * SHUFFLE：随机不重复不做保证（简单随机），游标仍前进一格，切回 SEQUENCE 时接着走。
     *
     * 游标越界（用户手改 JSON 写了个 999）一律先夹回合法范围，不抛异常。
     */
    fun pick(
        files: List<String>,
        index: Int,
        order: ImageOrder,
        random: Random,
    ): Pick {
        if (files.isEmpty()) return Pick(null, 0)
        val size = files.size
        val cursor = if (index < 0) 0 else index % size
        val uri = if (order == ImageOrder.SHUFFLE) files[random.nextInt(size)] else files[cursor]
        return Pick(uri, (cursor + 1) % size)
    }
}