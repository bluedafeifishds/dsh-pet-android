package com.bigfish.dshpet

import android.content.Context
import android.util.Log
import coil.ImageLoader
import coil.decode.ImageDecoderDecoder
import coil.disk.DiskCache
import coil.memory.MemoryCache
import coil.EventListener
import coil.request.ErrorResult
import coil.request.ImageRequest
import coil.request.SuccessResult

/**
 * 全工程**唯一**的 Coil 加载器（dsh155）。
 *
 * 为什么必须有这一个单例：
 * 1. **Coil 2 的动图解码器不会自动生效**。`coil-gif` 的 aar 里没有任何 `META-INF/services`，
 *    `coil-base` 也不通过 ServiceLoader 找解码器——必须显式
 *    `components { add(ImageDecoderDecoder.Factory()) }`。不装的话 gif / 动画 webp **只显示第一帧**，
 *    而用户 2026-10-25 的原话正是「必须支持 jpg/png/webp 及 gif 动图」。
 * 2. **两份 loader 就是两份内存缓存**：图片事件（[ImageHost]）与 Compose 界面（背景层）各自 new 一个，
 *    同一张图会被解码两次、占两份显存。统一后缓存只算一次。
 *
 * 用法：
 * - Compose：`MainActivity` 根部 `CompositionLocalProvider(LocalImageLoader provides PetImages.loader(this))`，
 *   之后所有 `AsyncImage` 自动走它（包括 `PetBackdropLayer`）。
 * - 非 Compose：[ImageHost] 直接取 [loader]。
 *
 * 不开启 `crossfade`：图片事件的淡出由 `ImageHost` 自己做，两者同时开会打架；
 * 背景层的淡入在请求里单独开。
 */
object PetImages {

    private const val TAG = "PetImages"

    /**
     * 共享 loader 的内存缓存上限（UB-05 起显式钉住）。
     *
     * 为什么是 32 MiB：照片墙单张 300px 缩略图 ≈ 351.6 KiB ⇒ 约 93 张，够 3 屏网格
     * 加宠物图事件（≤屏宽 40%，约 0.5~1 MiB/张）共用。
     *
     * ⚠️ **不许与 24 MiB 帧动画预算合并计算**：那是 `PetOverlayService.FRAME_BUDGET_BYTES`
     * 给 `FrameLoader` 的皮肤帧上限，与这里的位图缓存是两套东西。
     */
    const val MEMORY_CACHE_BYTES = 32L * 1024 * 1024

    /**
     * 共享 loader 的磁盘缓存上限（UB-05 起显式钉住）。
     *
     * Coil 2 的磁盘缓存存的是**源文件**（缩放结果只进内存），所以这里只省"重新读文件"；
     * 64 MiB 约等于 3 张 24 MiB 动图或 20~30 张 2~3 MB 照片。远小于 Coil 默认上限 250 MiB。
     */
    const val DISK_CACHE_BYTES = 64L * 1024 * 1024

    @Volatile
    private var cached: ImageLoader? = null

    /** 取全工程共用的 loader（首次调用时创建，线程安全）。 */
    fun loader(context: Context): ImageLoader {
        cached?.let { return it }
        return synchronized(this) {
            cached ?: ImageLoader.Builder(context.applicationContext)
                .components { add(ImageDecoderDecoder.Factory()) }
                // UB-05：不依赖 Coil 默认（内存 20% 堆 / 磁盘 2% 自由空间夹 10~250 MiB），
                // 显式给共享缓存设上限 —— 照片墙进来后它会被大量命中，不能无上限。
                .memoryCache {
                    MemoryCache.Builder(context.applicationContext)
                        .maxSizeBytes(MEMORY_CACHE_BYTES.toInt())
                        .build()
                }
                .diskCache {
                    DiskCache.Builder()
                        .directory(context.applicationContext.cacheDir.resolve("image_cache"))
                        .maxSizeBytes(DISK_CACHE_BYTES)
                        .build()
                }
                .eventListener(object : EventListener {
                    override fun onSuccess(request: ImageRequest, result: SuccessResult) {
                        // 诊断用（dsh155 真机验收，dsh156 修正说法）：
                        // 请求带 `scale()` 时 Coil 会把动画 drawable 包一层 `coil.drawable.ScaleDrawable`
                        // （它只实现 `Animatable`）——所以**动图生效时看到的是 ScaleDrawable，不是
                        // AnimatedImageDrawable**；只解首帧才是 `BitmapDrawable`。
                        Log.d(
                            TAG,
                            "ok src=${result.dataSource} drawable=" +
                                (result.drawable?.javaClass?.simpleName ?: "null") +
                                " data=${request.data}",
                        )
                    }

                    override fun onError(request: ImageRequest, result: ErrorResult) {
                        Log.w(TAG, "fail ${result.throwable.message} data=${request.data}")
                    }
                })
                .build()
                .also { cached = it }
        }
    }

    /** 测试缝：让单测能注入一个假 loader / 重置单例。 */
    internal fun replaceForTest(loader: ImageLoader?) {
        cached = loader
    }
}
