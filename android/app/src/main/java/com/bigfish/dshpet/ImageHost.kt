package com.bigfish.dshpet

import com.bigfish.dshpet.diag.diagAddView
import com.bigfish.dshpet.diag.diagRemoveView
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.Animatable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import coil.ImageLoader
import coil.load
import coil.size.Scale
import com.bigfish.dshpet.pool.ImageConfig
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

/**
 * 图片事件的**独立悬浮层**（P2.5 批 2，2026-10-25 真机反馈后修订）。
 *
 * 三条硬约束（用户拍板）：
 * ① **绝对不接收触摸**：窗口恒带 `FLAG_NOT_TOUCHABLE`。dsh45 刚把 `contentInsets`
 *    局部穿透调好，这一层如果吃掉一次触摸，用户就会看到「点桌面没反应」。
 *    所以这里**只加窗口、绝不碰 `PetView` 的 insets**。
 * ② **解码交给 Coil**：红线是「绝对不能手写 LocalImageLoader」（4K 原图/无损 WebP/
 *    大动图会 OOM）。本类只负责「把 uri 交给 Coil、把 drawable 贴上 ImageView」。
 * ③ **尺寸必须收**：只按屏幕短边一半解码，一张 3:4 竖图会占掉三分之一屏
 *    （用户原话「弹出来直接占了一大片屏幕」）。现在宽 ≤ 屏宽 40%、高 ≤ 屏宽 50%，
 *    等比缩放不拉伸。
 *
 * 窗口复用策略跟气泡一致：**每只宠物一个 ImageView，创建一次、之后只换内容**，
 * 避免每次点击都 add/removeView（那会让 `windowOps` 飙升）。
 */
internal class ImageHost(
    private val context: Context,
    private val windows: WindowManager,
    /** 屏幕可用区（安全区）像素矩形，用于夹住图片不跑出屏幕。 */
    private val safeArea: () -> SafeRect,
    /**
     * 图片**即将显示**时回调（参数是宠物 id）：调用方必须立刻收掉同一只宠物的台词气泡。
     *
     * 用户 2026-10-25 定的「绝对双向抢占」：图片和气泡**不许共存**，谁后触发谁把
     * 前一个顶掉并立刻销毁——不能容忍「被压在下面等它自然消失」。
     */
    private val onWillShow: (Int) -> Unit,
) {

    /** 一只宠物的图片层。 */
    private class Layer {
        var view: ImageView? = null
        var params: WindowManager.LayoutParams? = null
        /** 当前这次的锚点（桌宠**精灵**的屏幕矩形），布局完成时用它定位。 */
        var anchor: SafeRect? = null
        /** 每次显示自增，用来丢弃「慢的旧请求」迟到的回调。 */
        var token: Long = 0
        var hide: Runnable? = null
        /** 229：egg 模式才可触摸（点卡片关闭）；普通图片事件仍恒 NOT_TOUCHABLE。 */
        var egg = false
    }

    private val layers = HashMap<Int, Layer>()
    private val handler = Handler(Looper.getMainLooper())

    /**
     * 图片事件用的加载器：**与界面共用同一份**（[PetImages]），内存缓存只算一次。
     *
     * 默认 `allowHardware = true`：硬件位图不占 Java 堆，是防 OOM 的关键之一。
     * 不用 Coil 的 `crossfade`：淡出由本类自己做，两者会打架。
     *
     * **动图解码器由 [PetImages] 显式装上**（Coil 2 不会自动注册 `ImageDecoderDecoder`，
     * 不装的话 GIF/动画 WebP 只显示第一帧）。
     */
    private val loader: ImageLoader by lazy { PetImages.loader(context) }

    private var shown = 0L
    private var failed = 0L
    /** 私有副本 / 老 SAF URI 各显示过几次（真机验收用：私有化到底有没有生效）。 */
    private var shownLocal = 0L
    private var shownLegacy = 0L
    private val requestSeq = AtomicLong()

    /**
     * 提前把某只宠物的图片窗口建好（不可见）。
     *
     * **这不只是省一次 addView**：Android 同 type 的 overlay 窗口按**添加顺序**叠放，
     * 后加的在上层。图片层若在气泡之后创建，就会盖住台词气泡（用户 2026-10-25 明确
     * 要求「图片在气泡下方，不能遮挡文字」）。在宠物首帧就预建，天然保证图片层最底。
     */
    fun prewarm(petId: Int) {
        ensureLayer(petId)
    }

    /**
     * 显示一张图。
     *
     * @param key 私有副本传相对路径（`images/click/3f2a91c0.gif`）；老存档传 SAF URI
     * @param local true = [key] 是私有相对路径，false = `content://` URI
     * @param anchor 桌宠**精灵本体**在屏幕上的矩形（不是窗口外壳矩形！外壳是固定的
     *               566×403，精灵只占其中一块，按外壳定位会整体偏高/偏左）。
     * @param displayMs 显示多久开始淡出（= 用户的 `displayMs` 滑块值）。
     * @param playMs 这张图自身的播放上限（动图 ≤10 秒）；0 = 只受 [displayMs] 约束。
     */
    fun show(
        petId: Int,
        key: String,
        local: Boolean,
        displayMs: Int,
        anchor: SafeRect,
        playMs: Long = 0L,
        egg: Boolean = false,
    ) {
        val layer = ensureLayer(petId) ?: return
        val view = layer.view ?: return
        layer.egg = egg
        layer.params?.let { p ->
            p.flags = if (egg) {
                // 229 彩蛋卡：只有 egg 模式可触摸，点卡片关闭；事件图片不受影响。
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            } else {
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            }
            view.isClickable = egg
            view.isFocusable = false
            view.setOnClickListener(if (egg) View.OnClickListener { clear(petId) } else null)
            view.contentDescription = if (egg) "彩蛋，点击关闭" else null
            if (view.isAttachedToWindow) {
                runCatching { windows.updateViewLayout(view, p) }
            }
        }
        // 双向抢占（先手方向）：图片要出来的这一刻，同宠物的台词气泡立刻收掉。
        onWillShow(petId)
        val token = requestSeq.incrementAndGet()
        layer.token = token
        layer.anchor = anchor

        // 上一次的淡出任务必须取消：否则它会在新图刚显示时把 alpha 拉回 0。
        layer.hide?.let { handler.removeCallbacks(it) }
        layer.hide = null
        view.alpha = 1f
        view.visibility = View.VISIBLE
        // 换图前先把上一张动图停掉，否则旧动画会在后台继续解码（发热的经典来源）。
        stopAnimation(view)

        val density = context.resources.displayMetrics.density
        val area = safeArea()
        // 显示上限：宽 ≤ 屏宽 40%（用户明确给的数），高 ≤ 屏宽 50%（≈屏高 22%）。
        // 两者都按**屏宽**算，横向竖向的图都不会突然变成一整屏。
        val maxW = (area.width * MAX_WIDTH_RATIO).toInt()
            .coerceAtLeast((MIN_EDGE_DP * density).toInt())
        val maxH = (area.width * MAX_HEIGHT_RATIO).toInt()
            .coerceAtLeast((MIN_EDGE_DP * density).toInt())

        // 私有副本还原成真实文件；老存档原样交给 Coil 走 content://。两者对 Coil 都是
        // `Any`，区别只在"授权失效时前者还能开、后者会失败"。
        val data: Any = if (local) File(context.filesDir, key) else key
        // 动图自身的播放上限（≤10 秒）与用户的显示时长取小，两者都必须满足。
        val visibleMs = if (playMs > 0L) minOf(displayMs.toLong(), playMs) else displayMs.toLong()

        view.load(data, loader) {
            // 解码框就是显示上限：Coil 按 FIT 解出不超过 maxW×maxH 的位图，
            // 而不是先解 4K 再缩（那正是 OOM 最常见的来源）。
            size(maxW, maxH)
            scale(Scale.FIT)
            listener(
                onSuccess = { _, result ->
                    // 迟到的旧请求：期间又点了别的图或已经收起，直接丢弃。
                    if (layer.token != token) return@listener
                    shown++
                    if (local) shownLocal++ else shownLegacy++
                    // 动图：显式 start（同 type 的复用 View 上，上一张的 stop 会延续过来）。
                    startAnimation(view)
                    val iw = result.drawable.intrinsicWidth
                    val ih = result.drawable.intrinsicHeight
                    if (iw > 0 && ih > 0) {
                        // WRAP_CONTENT 的 overlay 窗口不会自己按 drawable 收窄，
                        // 必须把算好的显示尺寸显式写进 LayoutParams。
                        val k = minOf(maxW.toFloat() / iw, maxH.toFloat() / ih, 1f)
                        val w = (iw * k).roundToInt().coerceAtLeast(1)
                        val h = (ih * k).roundToInt().coerceAtLeast(1)
                        layer.params?.let {
                            it.width = w
                            it.height = h
                        }
                    }
                    place(layer, view, anchor, density)
                    if (egg) {
                        // 彩蛋卡不自动淡出，等用户点卡片关闭。
                        layer.hide?.let { handler.removeCallbacks(it) }
                        layer.hide = null
                    } else {
                        scheduleFade(layer, view, visibleMs)
                    }
                },
                onError = { _, _ ->
                    if (layer.token != token) return@listener
                    // 文件被删/URI 失效/格式不支持（含 0 字节文件）：静默收起，绝不弹错、绝不崩。
                    failed++
                    view.visibility = View.INVISIBLE
                },
            )
        }
    }

    /** 229：彩蛋卡 = 复用同一层，只把触摸标志切成可点；点卡片关闭。 */
    fun showEgg(
        petId: Int,
        key: String,
        local: Boolean,
        anchor: SafeRect,
    ) {
        show(petId, key, local, displayMs = 0, anchor = anchor, egg = true)
    }

    /** 立刻收起某只宠物的图片层（停止服务/关闭开关/切形象时调用）。 */
    fun clear(petId: Int) {
        val layer = layers[petId] ?: return
        layer.token = requestSeq.incrementAndGet()
        layer.hide?.let { handler.removeCallbacks(it) }
        layer.hide = null
        layer.egg = false
        layer.view?.let { stopAnimation(it) }
        layer.view?.visibility = View.INVISIBLE
        layer.view?.alpha = 1f
        layer.params?.let { p ->
            p.flags = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            layer.view?.isClickable = false
            layer.view?.setOnClickListener(null)
            layer.view?.contentDescription = null
            if (layer.view?.isAttachedToWindow == true) {
                runCatching { windows.updateViewLayout(layer.view, p) }
            }
        }
    }

    /** 服务销毁：移除所有窗口。 */
    fun release() {
        handler.removeCallbacksAndMessages(null)
        layers.values.forEach { layer ->
            layer.view?.let {
                stopAnimation(it)
                runCatching { windows.diagRemoveView(it) }
            }
        }
        layers.clear()
    }

    /** dump 用：`imgLayer=shown:3 failed:0 windows:1 [0:vis=0 p=258x540@411,1509 real=258x540]`。 */
    fun debugSummary(): String {
        val detail = layers.entries.joinToString(";") { (id, layer) ->
            val v = layer.view
            val p = layer.params
            // `p=` 是 LayoutParams 的期望值，`real=` 是 View 真实测量值 ——
            // 两者必须一致，否则就是「参数改了但窗口没跟上」（dsh45 的教训）。
            "$id:vis=${v?.visibility} p=${p?.width}x${p?.height}@${p?.x},${p?.y}" +
                " real=${v?.width}x${v?.height} inWin=${v?.isAttachedToWindow} fl=${p?.flags}" +
                " anim=${(v?.drawable as? Animatable)?.isRunning ?: false}"
        }
        return "imgLayer=shown:$shown failed:$failed local:$shownLocal legacy:$shownLegacy " +
            "windows:${layers.count { it.value.view != null }} [$detail]"
    }

    // ---- 内部 -------------------------------------------------------------

    /** 拿到（必要时创建）某只宠物的层。窗口只建一次，之后复用。 */
    private fun ensureLayer(petId: Int): Layer? {
        val layer = layers.getOrPut(petId) { Layer() }
        layer.view?.let { return layer }
        if (!windowsAvailable) return null

        val view = ImageView(context).apply {
            setBackgroundColor(Color.TRANSPARENT)
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            visibility = View.INVISIBLE
            // 这一层永远不该被点到，View 层再加一道保险（窗口标志才是真正的拦截）。
            isClickable = false
            isFocusable = false
        }
        val p = WindowManager.LayoutParams(
            // 用具体 1×1 而不是 WRAP_CONTENT：WRAP_CONTENT 的窗口在内容为空时是 0×0，
            // 部分系统会直接拒绝或留一个无尺寸窗口；1×1 可见性交给 INVISIBLE 控制。
            1,
            1,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // 用户红线：绝对不接收触摸。NOT_TOUCHABLE 必须在这里，不能靠 View 层面兜。
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                // 不加这个，y 会相对「去掉状态栏的 app 区域」，真机整体低一个状态栏高度（气泡踩过）。
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }
        return try {
            windows.diagAddView(view, p)
            layer.view = view
            layer.params = p
            // 图片尺寸要等 Coil 解码完成、LayoutParams 被改写之后才知道，
            // 所以定位挂在 layout 上（那时 p.width/height 已经是显示尺寸）。
            view.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                val anchor = layer.anchor ?: return@addOnLayoutChangeListener
                if (view.visibility != View.VISIBLE) return@addOnLayoutChangeListener
                place(layer, view, anchor, context.resources.displayMetrics.density)
            }
            layer
        } catch (e: RuntimeException) {
            android.util.Log.e("PetImage", "Cannot attach image layer", e)
            null
        }
    }

    private val windowsAvailable: Boolean
        get() = Settings.canDrawOverlays(context) ||
            context.checkSelfPermission(android.Manifest.permission.SYSTEM_ALERT_WINDOW) ==
            PackageManager.PERMISSION_GRANTED

    /**
     * 贴着**精灵**摆：默认在头顶正上方居中，上方空间不足则翻到下方，最后夹进安全区。
     *
     * 尺寸一律取 `LayoutParams` 里的显式值，**不读 `measuredWidth`**：调用方刚改完
     * LayoutParams 时测量值还是旧的，读它会算出错的位置。
     */
    private fun place(layer: Layer, view: ImageView, anchor: SafeRect, density: Float) {
        val p = layer.params ?: return
        val w = p.width
        val h = p.height
        if (w <= 0 || h <= 0) return
        val gap = (GAP_DP * density).toInt()
        val area = safeArea()
        // 水平：对齐精灵中心（不是窗口中心）。
        val x = (anchor.left + (anchor.width - w) / 2)
            .coerceIn(area.left, (area.right - w).coerceAtLeast(area.left))
        // 垂直：图片底边贴在精灵头顶上方 gap 处；上方放不下就翻到脚下。
        val above = anchor.top - h - gap
        val below = anchor.bottom + gap
        val y = when {
            above >= area.top -> above
            below + h <= area.bottom -> below
            // 上下都放不下（宠物贴满屏）：压在下沿，至少能看见一半。
            else -> (area.bottom - h).coerceAtLeast(area.top)
        }
        // **四字段全比**，不能只比 x/y：连续点同一位置时尺寸会变（不同比例的图），
        // 只比坐标会跳过 updateViewLayout，新尺寸就永远不生效（dsh45 同款教训）。
        if (p.x == x && p.y == y && p.width == w && p.height == h) {
            if (view.isAttachedToWindow) return
        }
        p.x = x
        p.y = y
        p.width = w
        p.height = h
        try {
            windows.updateViewLayout(view, p)
            PetRuntime.windowOps.incrementAndGet()
        } catch (_: RuntimeException) {
            // 窗口已被移除；下一次 show 会重建。
            layer.view?.let { runCatching { windows.diagRemoveView(it) } }
            layer.view = null
            layer.params = null
        }
    }

    private fun scheduleFade(layer: Layer, view: ImageView, visibleMs: Long) {
        val ms = visibleMs.coerceIn(
            ImageConfig.MIN_DISPLAY_MS.toLong(),
            ImageConfig.MAX_DISPLAY_MS.toLong(),
        )
        val fade = Runnable {
            view.animate()
                .alpha(0f)
                .setDuration(FADE_MS)
                .withEndAction {
                    view.visibility = View.INVISIBLE
                    view.alpha = 1f
                    // 淡出结束才停动画：停在可见的那段时间里它必须正常播放。
                    stopAnimation(view)
                }
                .start()
        }
        layer.hide = fade
        handler.postDelayed(fade, ms)
    }

    /**
     * 动图控制。**必须按 `Animatable` 判，不能按 `AnimatedImageDrawable` 判**（dsh156 真机坐实）：
     *
     * 请求带了 `scale()` 时，Coil 会把解出来的 `AnimatedImageDrawable` 再包一层
     * `coil.drawable.ScaleDrawable` 才交给 View——而 `ScaleDrawable` 只实现 `Animatable`
     * （javap 实证：`extends Drawable implements Drawable$Callback, Animatable`）。
     * 所以旧写法 `as? AnimatedImageDrawable` **恒为 null**：`start()` 从来是空操作（gif 之所以会动，
     * 只是因为 `AnimatedImageDrawable` 默认自动播放），`stop()` 也从来是空操作 ——
     * 窗口 INVISIBLE、淡出结束、清空图层之后，gif 仍在后台按帧解码白烧 CPU/电。
     */
    private fun startAnimation(view: ImageView) {
        (view.drawable as? Animatable)?.start()
    }

    private fun stopAnimation(view: ImageView) {
        runCatching { (view.drawable as? Animatable)?.stop() }
    }

    private companion object {
        /** 淡出时长（用户要求「平滑淡出」，320ms 在 3 秒显示里不抢戏）。 */
        const val FADE_MS = 320L

        /** 图片最大宽度占屏宽比例（用户 2026-10-25 指定 40%）。 */
        const val MAX_WIDTH_RATIO = 0.40f

        /**
         * 图片最大高度占**屏宽**的比例。
         *
         * 用屏宽而不是屏高做基准：竖长图（3:4、9:16）在屏高基准下几乎不受约束，
         * 一张竖图仍能吃掉四分之一屏。按屏宽 50%（≈屏高 22%）收，横竖都稳。
         */
        const val MAX_HEIGHT_RATIO = 0.50f

        /** 图片与精灵头顶之间的缝隙。 */
        const val GAP_DP = 8f

        /** 任何一档都不允许小于这个值，否则超小图会被夹成看不见的一点。 */
        const val MIN_EDGE_DP = 96f
    }
}
