package com.bigfish.dshpet

import android.annotation.SuppressLint
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import kotlin.math.abs
import kotlin.math.hypot

/**
 * One pet's transparent surface. The window is sized to the **current** clip's alpha
 * box (see `PetOverlayService.render`): the window rectangle is also Android's touch
 * hit area, so keeping it tight is what stops transparent pixels from eating desktop
 * clicks. Each frame is drawn at the offset its crop has inside that box: the body
 * anchor stays where the engine put it.
 */
@SuppressLint("ViewConstructor") // Constructed by the service, never inflated from XML.
class PetView(
    context: Context,
    val petId: Int,
    private val engine: PetEngine,
    private val listener: Listener,
) : View(context) {
    interface Listener {
        fun onChanged(petId: Int)

        fun onPressed(petId: Int)

        fun onReleased(petId: Int)

        fun onClicked(petId: Int)

        fun onMenu(petId: Int)

        /** 224：摸头识别成立（只回调一次；不触发点击音/Q 弹）。 */
        fun onHeadPat(petId: Int)
    }

    var renderScale = 1.0
    /** 220：Q 弹配置（服务按 PetOptions 下发；纯绘制，不碰触摸/物理）。 */
    var squashEnabled = true
    var squashDurationMs = 220
    var squashBounces = 1
    var squashStrength = 1f
    /** 224：摸头开关；关掉后身上只走普通点击/拖拽。 */
    var headPatEnabled = true
    var lastGesture = "none"
        private set

    /**
     * 真正画到 `canvas.drawBitmap` 之后的帧数（**每只独立**，`dsh286` 诊断）。
     *
     * 为什么不能只看全局 `PetRuntime.draws`：那是所有宠物加起来的数，母宠在画它就在涨，
     * 完全掩盖"这一只从没画出来"。`drawn` 与 [skippedNoFrame] 一起，才能把
     * "画了但看不见" 和 "根本没画（onDraw 第一行就 return）" 分开。
     */
    var drawnFrames = 0L
        private set

    /** `onDraw` 因 `display.frame == null` 早退的次数（从没解出帧的直接证据）。 */
    var skippedNoFrame = 0L
        private set


    /** 需求 1：精灵跟着手机重力转的角度（度，顺时针为正，正下方 = 0）。 */
    var rotationDegrees = 0.0
        private set

    /** 229：当前实际绘制角（常态倾斜 + 黄金回旋），触摸区 AABB 用同一个值。 */
    val visualRotationDegrees: Double get() = rotationDegrees + spinDegrees

    /** 需求 2：空中护头姿势 0..1（1 = 缩成一团）。 */
    var curl = 0.0
        private set

    /** 服务按同一份外壳摆放窗口，这里按它绘制（含绘制位移与旋转中心）。 */
    private var rotationFrame = RotationFrame(0, 0, 0f, 0f, 0f, 0f)
    private var union = SourceBox(0.0, 0.0, 640.0, 360.0)
    private val display = DisplayState<Bitmap>()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val sourceRect = Rect()
    private val destinationRect = RectF()
    /** [Squash.writeGeometry] 的复用缓冲：onDraw 每帧都用它，见 Bug-02。 */
    private val squashRect = FloatArray(4)
    /** clip 在窗口里的绘制偏移缓存（按 crop 引用 + 比例），onDraw 不再现场算。 */
    private var offsetLeft = 0f
    private var offsetTop = 0f
    private var offsetPadTop = 0.0
    private var offsetCrop: SourceBox? = null
    private var offsetScale = Double.NaN
    private var squashProgress = INACTIVE
    /** `dsh287` 临时诊断：上一帧绘制矩形日志的时间（**每个 view 各自节流 1s**，验完删）。 */
    private var lastRectLogMs = 0L
    private var squashAnimator: ValueAnimator? = null
    private var tracker: VelocityTracker? = null
    private var downX = 0f
    private var downY = 0f
    private var originX = 0.0
    private var originY = 0.0
    private var moved = false
    private var menuOpened = false
    private var headPatArmed = false
    private var headPatDone = false
    private val headPatDetector by lazy {
        HeadPatDetector(legPx = 8f * resources.displayMetrics.density,
            maxNetPx = 24f * resources.displayMetrics.density, windowMs = 600L)
    }
    /** 黄金回旋特效角（−360→0）；常态恒 0。 */
    private var spinDegrees = 0.0
    private var spinAnimator: ValueAnimator? = null

    /**
     * 菜单叠加态：由 [PetOverlayService] 在 `showActions()` / `closeMenu()` 里设置。
     *
     * dsh109 真机 Bug 2 的修法：菜单开着的时候，宠物窗口**一条触摸都不接**。
     * 旧行为是「点卡片外的宠物本体 → DOWN → beginDrag() → 解吸」，用户看到的就是
     * 「菜单时的点击会解吸」。挡住这一层比在引擎里逐条兜底更可靠：菜单期间根本不该有拖拽语义。
     */
    @Volatile
    var menuOpen: Boolean = false
    private var activePointer = -1
    private var releaseVelocityX = 0f
    private var releaseVelocityY = 0f
    private var lastMoveTime = 0L
    private val longPress = Runnable {
        if (!moved && activePointer >= 0) {
            menuOpened = true
            // 长按期间手指的细微抖动会被「零死区」跟手放大成几像素偏移，
            // 出菜单这一刻把位置退回按下点，免得菜单开着、宠物歪着（用户 2026-10-25）。
            engine.placeAt(originX, originY)
            // **不要在这里 cancelDrag()**：那会走 idle() 让重力在下一帧接管，
            // 空中长按呼出菜单的宠物就会继续下坠（用户 2026-10-25 问题 4/5）。
            //
            // ⚠️ 现状（dsh237/dsh238 之后）：服务侧 `showActions()` **不再冻结物理了**
            // （用户 2026-11-21 改口径：菜单开着宠物要能自由走动）。空中不掉的保护
            // 已经搬到引擎：`PetEngine.settle()` 里 `menuPose != null && airborne` 时
            // 只冻竖直方向，动画照常循环。
            //
            // **改这里之前先看 `PetEngine.settleAtWall`：`DRAG → idle()` 那一步就是
            // "空中开始下坠"的开关** —— 两处必须同时成立，只改一处就会重现 2026-11-21 的
            // "空中长按呼出菜单 → 宠物掉下去"。
            listener.onMenu(petId)
        }
    }

    private companion object {
        /** 0..1 while the Q 弹 pulse plays; anything below zero means "not squashing". */
        const val INACTIVE = -1.0
    }

    init {
        contentDescription = context.getString(R.string.app_name)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        isClickable = true
        isLongClickable = true
    }

    /**
     * Fixed geometry for this character and size.
     *
     * [union] must be the **same** box the window shell was built from
     * (`catalog.unionCrop`) — the drawing offset and the window rectangle have to share
     * one origin. Passing the current clip's crop instead shifts the sprite by
     * `(crop.left - union.left) * scale` relative to the window (真机上 109px),
     * which silently moves the hit test off the fish.
     */
    fun configure(union: SourceBox, scale: Double, padTop: Double = 0.0) {
        val changed = this.union != union || renderScale != scale || offsetPadTop != padTop
        this.union = union
        renderScale = scale
        offsetPadTop = padTop
        // 并集/比例/装扮上边余量变了，缓存的绘制偏移就作废（Bug-02 的缓存必须能被这一处打掉）。
        if (changed) offsetCrop = null
        if (changed && display.frame != null) invalidate()
    }

    /** 服务算好的旋转外壳（需求 1）：绘制位移与旋转中心都从这里来。 */
    fun applyFrame(frame: RotationFrame) {
        if (rotationFrame == frame) return
        rotationFrame = frame
        invalidate()
    }

    /**
     * 每帧推进姿态（需求 1/2）：按最短路径 + 限速逼近目标角度，避免 ±180° 处绕远路、
     * 也避免手抖让它抽风；[guarding] 为真时缩成一团护住头，落地自然展开。
     */
    fun orient(targetDegrees: Double, guarding: Boolean, seconds: Double) {
        val nextRotation = PetOrientation.approach(rotationDegrees, targetDegrees, seconds)
        val nextCurl = PetOrientation.approachCurl(curl, if (guarding) 1.0 else 0.0, seconds)
        if (nextRotation == rotationDegrees && nextCurl == curl) return
        rotationDegrees = nextRotation
        curl = nextCurl
        invalidate()
    }

    /**
     * Shows a decoded frame. A null frame means the decoder is still behind: the
     * previous frame *and its crop* stay on screen together, so a clip switch can
     * never paint the old image with the new geometry.
     */
    fun present(frame: FrameLoader.DecodedFrame?, crop: SourceBox, mirrored: Boolean) {
        if (display.present(frame?.bitmap, frame?.revision ?: -1L, crop, mirrored)) invalidate()
    }

    /** Starts the desktop's Q 弹 pulse: wider and shorter, bottom anchored. */
    fun squash() {
        if (!squashEnabled) return
        cancelSquash()
        squashProgress = 0.0
        squashAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = squashDurationMs.coerceIn(100, 500).toLong()
            interpolator = LinearInterpolator()
            addUpdateListener {
                squashProgress = (it.animatedValue as Float).toDouble()
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    squashProgress = INACTIVE
                    squashAnimator = null
                    invalidate()
                }
            })
            start()
        }
    }

    /**
     * `dsh287` 临时诊断（验完删）：把这一帧真正用到的绘制矩形链打成一条日志。
     *
     * 为什么放在 onDraw 之外：`OnDrawAllocationTest` 禁止 onDraw 体内出现字符串拼接
     * （Bug-02：每帧分配会抖）。调用点按 view 节流 ≤1 次/秒，所以这里拼字符串的频率
     * 也就是 1/秒，不影响帧率。
     */
    private fun logDrawRect(bitmap: Bitmap, crop: SourceBox) {
        Log.d("PetOverlay", "draw rect: pet=$petId view=${width}x${height} scale=$renderScale" +
            " bmp=${bitmap.width}x${bitmap.height} off=$offsetLeft,$offsetTop" +
            " src=[${sourceRect.left},${sourceRect.top},${sourceRect.right},${sourceRect.bottom}]" +
            " dst=[${destinationRect.left},${destinationRect.top}," +
            "${destinationRect.right},${destinationRect.bottom}]" +
            " crop=[${crop.left},${crop.top},${crop.right},${crop.bottom}]" +
            " union=[${union.left},${union.top},${union.right},${union.bottom}]")
    }

    /**
     * 黄金回旋：**专属特效通道**，700ms 从 0 转到 −360°，OutCubic，结束强制回 0。
     *
     * 常态“永远直立”约束不变：这里只改 `spinDegrees`，不碰 `orientation`/`TURN_RATE`；
     * 窗口外壳不重排，45° 角落允许裁切（用户已接受）。与 Q 弹相同，纯绘制变换。
     */
    fun goldenSpin() {
        spinAnimator?.removeAllListeners()
        spinAnimator?.removeAllUpdateListeners()
        spinAnimator?.cancel()
        spinDegrees = 0.0
        spinAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 700L
            // OutCubic: cubic-bezier(0.215, 0.61, 0.355, 1)
            interpolator = PathInterpolator(0.215f, 0.61f, 0.355f, 1f)
            addUpdateListener {
                spinDegrees = -360.0 * (it.animatedValue as Float)
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    spinDegrees = 0.0
                    spinAnimator = null
                    invalidate()
                }
            })
            start()
        }
    }

    private fun cancelSpin() {
        spinAnimator?.removeAllListeners()
        spinAnimator?.removeAllUpdateListeners()
        spinAnimator?.cancel()
        spinAnimator = null
        spinDegrees = 0.0
    }

    private fun cancelSquash() {
        squashAnimator?.removeAllListeners()
        squashAnimator?.removeAllUpdateListeners()
        squashAnimator?.cancel()
        squashAnimator = null
        squashProgress = INACTIVE
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val current = display.frame
        if (current == null) {
            skippedNoFrame++
            return
        }
        // Bug-02：onDraw 里**一个对象都不许分配**（GC 抖动就是拖动/游走时那点卡顿的根因）。
        // 偏移按 clip 缓存（同一段动画的 crop 实例是稳定的，按引用比对即可），
        // Q 弹几何写进复用的 FloatArray，不再每帧 new 一个 ContentOffset / FloatArray。
        ensureOffset(current.crop)
        // 窗口按旋转后的外接框重排过，绘制原点要跟着挪（需求 1）。
        val left = offsetLeft + rotationFrame.shiftX
        val top = offsetTop + rotationFrame.shiftY
        val width = (current.crop.width * renderScale).toFloat()
        val height = (current.crop.height * renderScale).toFloat()
        if (squashProgress >= 0.0) {
            Squash.writeGeometry(left, top, width, height, squashProgress,
                squashBounces, squashStrength, squashRect)
            destinationRect.set(squashRect[0], squashRect[1], squashRect[0] + squashRect[2],
                squashRect[1] + squashRect[3])
        } else {
            destinationRect.set(left, top, left + width, top + height)
        }
        sourceRect.set(current.crop.left.toInt(), current.crop.top.toInt(),
            current.crop.right.toInt(), current.crop.bottom.toInt())
        // `dsh287` 临时诊断（lead 2026-12-02；第三方形象"在画、屏幕上看不到"，只观察不改逻辑）：
        // 一次打全绘制链：view/位图/绘制偏移/源矩形/目标矩形/crop/union。
        // 按**本 view**节流 1s；字符串拼装在 [logDrawRect] 里做，onDraw 体内不能出现
        // 分配型写法（`OnDrawAllocationTest` 会红，Bug-02）。
        val rectNowMs = SystemClock.uptimeMillis()
        if (rectNowMs - lastRectLogMs >= 1000L) {
            lastRectLogMs = rectNowMs
            logDrawRect(current.bitmap, current.crop)
        }
        canvas.save()
        // 需求 1/2：旋转与「缩成一团」都以**身体中心**为原点。
        // 旋转已作废（用户 2026-10-18 晚红牌）：targetDegrees 恒为 [PetOrientation.UPRIGHT]，
        // 这一支永远不进。保留是为了窗口外接框/命中判定/绘制共用同一个角度口径——
        // 要恢复旋转只要让服务层再传真实角度即可。
        // 224：黄金回旋是**临时特效角**，叠加在常态 rotationDegrees 上；结束回 0。
        val totalRotation = rotationDegrees + spinDegrees
        if (abs(totalRotation) > 1e-6) {
            canvas.rotate(totalRotation.toFloat(), rotationFrame.pivotX, rotationFrame.pivotY)
        }
        val curlScale = PetOrientation.curlScale(curl)
        if (curlScale < 1.0) {
            val k = curlScale.toFloat()
            canvas.scale(k, k, rotationFrame.pivotX, rotationFrame.pivotY)
        }
        if (current.mirrored) {
            canvas.scale(-1f, 1f, destinationRect.centerX(), destinationRect.centerY())
        }
        canvas.drawBitmap(current.bitmap, sourceRect, destinationRect, paint)
        canvas.restore()
        PetRuntime.draws.incrementAndGet()
        drawnFrames++
    }


    /**
     * 缓存这一帧的绘制偏移（Bug-02）。`ClipSpec.crop` 是每段动画一个稳定实例，
     * 所以同一段动画里 crop === offsetCrop 直接命中；换段（引用变）或改尺寸才重算。
     */
    private fun ensureOffset(crop: SourceBox) {
        if (crop === offsetCrop && offsetScale == renderScale) return
        val offset = WindowGeometry.contentOffset(crop, union, renderScale)
        offsetLeft = offset.x
        // 窗口顶部多出的“装扮上边余量”：帧和装扮一起下移，窗口本身由服务上移同量。
        offsetTop = offset.y + (offsetPadTop * renderScale).toFloat()
        offsetCrop = crop
        offsetScale = renderScale
    }

    /**
     * 落点是不是真在精灵身上。悬浮窗尺寸是**全 clip 的 alpha 并集**，待机时可见精灵只占窗口
     * 宽度的 61%（真机每侧约 100px 透明区）——这些透明区**不许吃点击**，否则点桌面图标会变成
     * 点桌宠（用户 2026-10-18 拍板「触控优先级最高」）。两层判定：先按外接框粗筛，再看源像素
     * 的 alpha（外接框的框角上仍有真透明）。
     */
    private fun hitsSprite(viewX: Float, viewY: Float): Boolean {
        val current = display.frame ?: return false
        if (destinationRect.isEmpty) return false
        val rect = currentRect()
        val frame = SpriteHit.toFrameSpace(viewX.toDouble(), viewY.toDouble(),
            rotationFrame.pivotX.toDouble(), rotationFrame.pivotY.toDouble(),
                rotationDegrees + spinDegrees, PetOrientation.curlScale(curl))
        // 余量按本机密度换算（dp），不写死 px：不同 dpi 的机器上手指宽容度才一致。
        val slack = SpriteHit.slackPx(resources.displayMetrics.density)
        if (!SpriteHit.containsFramePoint(frame, rect, slack)) return false
        return opaqueNear(current, frame, rect)
    }

    /** 精灵覆盖的矩形（视图坐标，已含旋转与护头缩放）：调试 dump 与真机验收算点击点用。 */
    fun hitBounds(): RectF? {
        display.frame ?: return null
        if (destinationRect.isEmpty) return null
        val box = SpriteHit.footprint(currentRect(),
            rotationFrame.pivotX.toDouble(), rotationFrame.pivotY.toDouble(),
                rotationDegrees + spinDegrees, PetOrientation.curlScale(curl))
        return RectF(box.left.toFloat(), box.top.toFloat(), box.right.toFloat(), box.bottom.toFloat())
    }

    private fun currentRect(): HitRect = HitRect(destinationRect.left.toDouble(),
        destinationRect.top.toDouble(), destinationRect.right.toDouble(),
        destinationRect.bottom.toDouble())

    /** 外接框里也有真透明的框角：在落点周围读 3×3 个源像素，全是空心的就不算点在精灵上。 */
    private fun opaqueNear(current: DisplayState.Frame<Bitmap>, frame: SpriteHit.Point,
                           rect: HitRect): Boolean {
        if (rect.width == 0.0 || rect.height == 0.0) return true
        val source = SpriteHit.sourcePoint(frame, rect, current.crop, current.mirrored)
        val (px, py) = SpriteHit.pixel(source)
        return try {
            var opaque = false
            for (dy in -1..1) {
                for (dx in -1..1) {
                    val sx = px + dx
                    val sy = py + dy
                    if (sx < 0 || sy < 0 || sx >= current.bitmap.width ||
                        sy >= current.bitmap.height) continue
                    if (Color.alpha(current.bitmap.getPixel(sx, sy)) >= SpriteHit.ALPHA_FLOOR) {
                        opaque = true
                        break
                    }
                }
                if (opaque) break
            }
            opaque
        } catch (error: RuntimeException) {
            // HARDWARE 位图之类读不到像素时退回外接框结论：宁可多认一点，也不能让整只精灵点不到。
            Log.w("PetOverlay", "sprite alpha probe unavailable", error)
            true
        }
    }

    override fun performClick(): Boolean {
        super.performClick()
        engine.click()
        squash()
        listener.onClicked(petId)
        listener.onChanged(petId)
        return true
    }

    override fun performLongClick(): Boolean {
        listener.onMenu(petId)
        return true
    }

    /** 系统触摸抖动阈值（px）。只读一次：ACTION_MOVE 在 120Hz 屏上每 8ms 一条，不值得每条都查一次配置。 */
    private val touchSlop: Float by lazy { ViewConfiguration.get(context).scaledTouchSlop.toFloat() }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val traceStart = System.nanoTime()
        // 系统层打点：这条事件从 InputDispatcher 产生到交到我们手上躺了多久（用户 2026-10-25）。
        TouchTrace.queued(SystemClock.uptimeMillis(), event.eventTime)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (menuOpen) {
                    // dsh109：菜单叠加态不接触摸（真机 Bug 2：菜单开着点宠物会解吸）。
                    // 消费掉而不是 return false —— 漏给下层就成了「点宠物点到了桌面图标」。
                    //
                    // ★ dsh110 修正（真机「关菜单后彻底植物人」）：这里只许看 `menuOpen`
                    //   这个**服务侧拥有的**状态。上一版把 `menuOpened`（本手势内的临时标记）
                    //   也串进来，而它只在 DOWN 之后才会被清——于是长按出过一次菜单后，
                    //   这个标记永远为 true，**之后每一条 DOWN 都被吃掉**，宠物彻底点不动、
                    //   拖不动、也再长按不出来，只能杀进程。
                    lastGesture = "menu-open-blocked"
                    return true
                }
                if (!hitsSprite(event.x, event.y)) {
                    // dsh286 临时诊断（lead 2026-11-29 要求；定位白厄"完全收不到点"验完即删）：
                    // 打**完整矩形**而不是布尔——dest=[0,0,0,0] 才是"从没画过"，
                    // 有值但不含 (x,y) 是坐标口径，含 (x,y) 才轮到 opaqueNear 的 3×3 像素。
                    val missCrop = display.frame?.crop
                    Log.d("PetOverlay", "hitsSprite=false pet=$petId frameNull=${display.frame == null}" +
                        " dest=[${destinationRect.left},${destinationRect.top},${destinationRect.right},${destinationRect.bottom}]" +
                        " view=[${width},${height}] union=[${union.left},${union.top},${union.right},${union.bottom}]" +
                        " crop=[${missCrop?.left},${missCrop?.top},${missCrop?.right},${missCrop?.bottom}]" +
                        " scale=$renderScale x=${event.x} y=${event.y}")
                    // 透明区不消费（用户 2026-10-18 拍板「触控优先级最高」）：事件要让给下面的
                    // 桌面图标。留痕 "miss" 供 adb 观察（真机 A/B 验收靠它）。
                    lastGesture = "miss"
                    return false
                }
                activePointer = event.getPointerId(0)
                tracker?.recycle()
                tracker = VelocityTracker.obtain()
                trackScreenMovement(event)
                downX = event.rawX; downY = event.rawY
                originX = engine.x; originY = engine.y
                moved = false; menuOpened = false
                headPatDone = false
                // 224 修正：起手已在 hitsSprite 的不透明像素上（透明区根本不会走到这里）；
                // 不再用 head_box（它含头顶空气）。后续反向只要仍在窗口内即可。
                headPatArmed = headPatEnabled
                if (headPatArmed) headPatDetector.reset(event.rawX, event.eventTime)
                releaseVelocityX = 0f; releaseVelocityY = 0f; lastMoveTime = event.eventTime
                engine.beginDrag()
                TouchTrace.down(SystemClock.uptimeMillis())
                lastGesture = "down"
                listener.onPressed(petId)
                postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                listener.onChanged(petId)
            }
            MotionEvent.ACTION_MOVE -> {
                if (activePointer < 0 || menuOpened) return true
                TouchTrace.moves.incrementAndGet()
                // 224 摸头：起手已由 hitsSprite 保证在不透明像素上；后续都在窗口内即可。
                if (headPatArmed && !headPatDone &&
                    (event.x < 0f || event.y < 0f || event.x > width || event.y > height)) {
                    headPatArmed = false
                }
                if (headPatArmed && !headPatDone &&
                    event.x >= 0f && event.y >= 0f && event.x <= width && event.y <= height &&
                    headPatDetector.onMove(event.rawX, event.eventTime)) {
                    headPatDone = true
                    removeCallbacks(longPress)
                    engine.cancelDrag()
                    engine.placeAt(originX, originY)
                    lastGesture = "head-pat"
                    listener.onHeadPat(petId)
                    listener.onChanged(petId)
                }
                if (headPatDone) return true
                trackScreenMovement(event)
                tracker?.computeCurrentVelocity(1000)
                releaseVelocityX = tracker?.getXVelocity(activePointer) ?: 0f
                releaseVelocityY = tracker?.getYVelocity(activePointer) ?: 0f
                lastMoveTime = event.eventTime
                val dx = event.rawX - downX
                val dy = event.rawY - downY
                // 用户 2026-10-24 方案 A：手指越过滑动阈值、确认是**拖拽**而不是点击/长按时，
                // 才换成 drag 贴图。换贴图会改窗口外接框（idle 252×274 → drag 264×308），
                // 是一次跨进程 relayout——放到这里做，成本被「手指已经在动」掩盖，不再表现为起手顿一下。
                if (!moved && hypot(dx, dy) > touchSlop) {
                    moved = true
                    removeCallbacks(longPress)
                    engine.startDragPose()
                    // 只量「换贴图」这一步的外观延迟；跟手延迟由第一次 dragTo 单独量。
                    TouchTrace.pose(SystemClock.uptimeMillis(), hypot(dx, dy).toDouble())
                }
                // 用户 2026-10-25「死磕跟手性」：**位置从第一个 MOVE 就跟**，不再等 slop。
                //
                // 真机实测（realme RMX3300 / Android 15，dsh21 打点）：事件排队 8ms、代码处理
                // 0.8ms、updateViewLayout 0.3ms 都不是瓶颈；而「DOWN → 开始跟手」实测 **120ms**
                // （2000ms/440px 慢速拖），起手跳变 25.8px。根因是 TouchSlop 是个**距离**：
                // 手指慢速起步时，跨过 21px 要一两百毫秒，这段时间宠物纹丝不动，然后猛地跳过去。
                // 这就是用户说的「0.1~0.5s 延迟 + 跳跃感」——纯代码问题，与系统无关。
                // 所以位移动画立刻开始；slop 只保留「换贴图 / 取消长按 / 判定是拖不是点」这三个职责。
                // 代价是点击时手指抖动会让宠物挪几像素，由 ACTION_UP 的未踩线分支原样退回。
                engine.dragTo(originX + dx / renderScale, originY + dy / renderScale)
                TouchTrace.firstDrag(SystemClock.uptimeMillis())
                // 跟手误差打点：手指走了多远 vs 宠物真的走了多远（屏幕 px）。
                val fingerPx = hypot(dx, dy)
                val petPx = hypot(engine.x - originX, engine.y - originY) * renderScale
                TouchTrace.lag.addMicros(abs(fingerPx - petPx).toLong())
                listener.onChanged(petId)
            }
            MotionEvent.ACTION_UP -> {
                if (activePointer < 0) return true
                removeCallbacks(longPress)
                if (headPatDone) {
                    // 摸头已消费这次手势：UP 回原位，跳过 release/performClick。
                    engine.placeAt(originX, originY)
                    finishGesture()
                    listener.onReleased(petId)
                    listener.onChanged(petId)
                    return true
                }
                // 用户 2026-10-25：位置从第一个 MOVE 就跟（零死区），但「点击」不能把宠物
                // 带走几像素——没踩过 slop 就说明用户只是想点它/长按它，位置原样退回。
                if (!moved) engine.placeAt(originX, originY)
                if (!menuOpened) {
                    if (moved) {
                        // ACTION_UP can clear VelocityTracker; use the last MOVE,
                        // but discard stale velocity after the finger has rested.
                        val age = event.eventTime - lastMoveTime
                        val fresh = age in 0L..150L
                        val vx = if (fresh) releaseVelocityX / renderScale else 0.0
                        val vy = if (fresh) releaseVelocityY / renderScale else 0.0
                        lastGesture = "release vx=$vx vy=$vy age_ms=$age"
                        engine.release(vx, vy)
                        listener.onReleased(petId)
                    } else performClick()
                }
                finishGesture()
                listener.onChanged(petId)
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                lastGesture = "cancel action=${event.actionMasked}"
                engine.cancelDrag()
                finishGesture()
                listener.onReleased(petId)
                listener.onChanged(petId)
            }
        }
        // 代码层耗时：从拿到事件到把窗口参数交给系统（含 updateViewLayout 的 Binder 调用）。
        TouchTrace.process.addNanos(traceStart, System.nanoTime())
        return true
    }

    private fun trackScreenMovement(event: MotionEvent) {
        // The overlay moves with the finger, so local coordinates hide its speed.
        // 每个 MOVE 都换算一次屏幕坐标。这里看着像「每次分配一个 MotionEvent」，其实
        // `MotionEvent.obtain`/`recycle` 走的是 framework 的**对象池**（obtain 从池里取、
        // recycle 归还），不产生 GC 压力——不要为了「零分配」去手写速度差分，那样手感会变。
        val screenEvent = MotionEvent.obtain(event)
        screenEvent.offsetLocation(event.rawX - event.x, event.rawY - event.y)
        tracker?.addMovement(screenEvent)
        screenEvent.recycle()
    }

    private fun finishGesture() {
        removeCallbacks(longPress)
        tracker?.recycle(); tracker = null
        activePointer = -1
        headPatArmed = false
        headPatDone = false
        // dsh110：手势结束必须把「本次手势里开过菜单」这个临时标记复位。
        // 不复位就是死锁：下一次 DOWN 先被判 menuOpened 挡掉，而清除它的代码在拦截之后。
        menuOpened = false
        TouchTrace.up()
    }

    // ---- 固定外壳下的局部触摸区（contentInsets；2026-10-25 真机验证通过）-----------

    /**
     * 当前触摸区 = `contentInsets` 的四个内缩量 `[left, top, right, bottom]`，
     * 全部是**本 View 的本地像素坐标**（窗口左上角为原点）。
     *
     * 由 `PetOverlayService.render` 每帧按当前 clip 写进来；`null` 表示还没算过，
     * 此时不设置 inset（等价于整窗可点，即改造前的旧行为）。
     */
    @Volatile
    private var touchInsets: IntArray? = null

    /**
     * 由 Service 每帧调用。insets 没变就不动 —— 拖动时绝大多数帧精灵矩形完全一样，
     * 少一次字段写入也少一次 `contentEquals` 之后的缓存失效。
     */
    /**
     * 由 Service 每帧调用。`null` = 不收缩（整窗可点，即退回动态窗口的旧行为）。
     * insets 没变就不动 —— 拖动时绝大多数帧精灵矩形完全一样。
     */
    fun applyTouchInsets(insets: IntArray?) {
        val old = touchInsets
        if (old == null && insets == null) return
        if (old != null && insets != null && old.contentEquals(insets)) return
        touchInsets = insets
    }

    /** 调试用：当前触摸区内缩量的文字形式（dump 里对账「触摸区到底缩到哪了」）。 */
    fun describeTouchInsets(): String = touchInsets?.joinToString(",") ?: "-"

    /**
     * 安装「窗口内局部触摸区」：把窗口的触摸范围收缩到精灵当前所在的矩形，
     * 其余透明区穿透给桌面。
     *
     * 【为什么需要它】窗口矩形在 Android 上就是触摸命中区。为了让窗口尺寸固定（换贴图不再
     * resize），窗口现在是「所有 clip 的并集外壳」，比精灵大一圈；不收缩触摸区的话那圈透明
     * 边会吃掉桌面点击，死区从 45.1% 涨到 53.3% —— 那正是用户 2026-10-24 明确否决的方案 B。
     *
     * 【通路】反射挂 `ViewTreeObserver.OnComputeInternalInsetsListener`，在回调里写
     * `TOUCHABLE_INSETS_CONTENT(1)` 并改 `contentInsets`（**public final Rect**，不需要
     * setAccessible）。真机（RMX3300 / Android 15 / realme UI 15）实测有效：窗口边角点击
     * `moves` 增量 0（穿透到桌面）、中央正常拖动，系统没有拦截（progress.md §28）。
     *
     * 【已排除的路，别再试】`Window.setTouchableRegion` 真机上根本不存在（`Window` 的 154
     * 个方法里 0 个含 region，且 `View.getWindow()` 对 overlay 窗口返回 null）；
     * `InternalInsetsInfo` 在 Android 15 上也没有任何 Region 字段，所以
     * `TOUCHABLE_INSETS_REGION` 无处可写 —— 只能矩形，做不到 alpha 异形轮廓。
     *
     * 【失败会怎样】整体包在 `runCatching` 里：反射挂不上只记 `regionProbe`，窗口照常工作
     * （触摸区 = 整窗，即旧行为），不会崩、也不会让宠物点不到。
     */
    internal fun installTouchInsets() {
        val vto = viewTreeObserver
        if (!vto.isAlive) {
            PetRuntime.regionProbe.set("vto-dead")
            return
        }
        runCatching {
            val listenerClass =
                Class.forName("android.view.ViewTreeObserver\$OnComputeInternalInsetsListener")
            val infoClass = Class.forName("android.view.ViewTreeObserver\$InternalInsetsInfo")
            val setInsets = infoClass.getMethod("setTouchableInsets", Integer.TYPE)
            val contentInsets = infoClass.getField("contentInsets")
            val handler = java.lang.reflect.InvocationHandler { _, method, args ->
                if (method.name == "onComputeInternalInsets" && args != null && args.isNotEmpty()) {
                    val info = args[0]
                    runCatching {
                        val fold = contentInsets.get(info) as android.graphics.Rect
                        val touch = touchInsets
                        // 本地坐标：窗口每帧都在动，用屏幕绝对坐标会让命中区糊成一片。
                        // touch == null 表示 Service 还没算过这一帧 —— 保持整窗可点（旧行为），
                        // 绝不能写成「0 内缩」以为等价：那会把触摸区钉成整窗，穿透失效。
                        if (touch != null) {
                            fold.set(touch[0], touch[1], touch[2], touch[3])
                            setInsets.invoke(info, 1) // TOUCHABLE_INSETS_CONTENT
                        }
                    }.onFailure {
                        PetRuntime.regionProbe.set(
                            "apply-fail:${it.javaClass.simpleName}:${it.message}",
                        )
                    }
                    PetRuntime.regionCallbacks.incrementAndGet()
                }
                null
            }
            val listener = java.lang.reflect.Proxy.newProxyInstance(
                listenerClass.classLoader, arrayOf(listenerClass), handler,
            )
            android.view.ViewTreeObserver::class.java
                .getMethod("addOnComputeInternalInsetsListener", listenerClass)
                .invoke(vto, listener)
            PetRuntime.regionProbe.set("installed")
        }.onFailure {
            PetRuntime.regionProbe.set("fail:${it.javaClass.simpleName}:${it.message}")
        }
    }

    override fun onDetachedFromWindow() {
        cancelSquash()
        cancelSpin()
        finishGesture()
        display.clear()
        super.onDetachedFromWindow()
    }
}
