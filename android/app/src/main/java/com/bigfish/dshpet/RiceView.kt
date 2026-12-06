package com.bigfish.dshpet

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration

/**
 * 一碗白饭的视图（需求 5）。碗和米是**画出来的**，不依赖任何素材文件——
 * 这样默认就有一碗像样的白饭，用户以后要换自己的图片也只需替换这一处绘制。
 *
 * 触摸只做一件事：把拖动增量交给服务（窗口位置归服务管），松手时报一个估算速度，
 * 让碗像被甩出去一样继续飞。
 */
class RiceView(context: Context, private val riceId: Int, private val listener: Listener) :
    View(context) {

    interface Listener {
        fun onRicePressed(id: Int)
        fun onRiceDragged(id: Int, dx: Float, dy: Float)
        fun onRiceReleased(id: Int, vx: Float, vy: Float)
    }

    private val density = resources.displayMetrics.density
    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()

    private val bowlFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#F7F3EB") }
    private val bowlStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#D6CEC1"); style = Paint.Style.STROKE; strokeWidth = 1.4f * density
    }
    private val rimFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FFFFFF") }
    private val emptyFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#EDE6D9") }
    private val riceFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val grainFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FFFFFF") }
    private val shadowFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
    private val path = Path()
    private val oval = RectF()

    /** 1 = 满满一碗，0 = 吃干净。由服务在吃东西时推进。 */
    var remaining = 1f
        set(value) {
            val next = value.coerceIn(0f, 1f)
            if (field != next) { field = next; invalidate() }
        }

    private var downRawX = 0f
    private var downRawY = 0f
    private var lastRawX = 0f
    private var lastRawY = 0f
    private var lastEventNanos = 0L
    private var velocityX = 0f
    private var velocityY = 0f
    private var dragging = false
    private var moved = false

    init {
        isClickable = true
        contentDescription = context.getString(R.string.feed_rice_name)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = event.rawX; downRawY = event.rawY
                lastRawX = event.rawX; lastRawY = event.rawY
                lastEventNanos = event.eventTime * 1_000_000
                velocityX = 0f; velocityY = 0f
                dragging = false
                moved = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - lastRawX
                val dy = event.rawY - lastRawY
                if (!dragging && (Math.abs(event.rawX - downRawX) > slop ||
                        Math.abs(event.rawY - downRawY) > slop)) {
                    dragging = true
                    listener.onRicePressed(riceId)
                }
                if (dragging) {
                    val now = event.eventTime * 1_000_000
                    val seconds = (now - lastEventNanos) / 1e9
                    if (seconds > 1e-3) {
                        // 平滑一下：单帧的抖动不该决定松手后的飞行方向。
                        velocityX = velocityX * .6f + (dx / seconds.toFloat()) * .4f
                        velocityY = velocityY * .6f + (dy / seconds.toFloat()) * .4f
                    }
                    lastEventNanos = now
                    lastRawX = event.rawX; lastRawY = event.rawY
                    moved = true
                    listener.onRiceDragged(riceId, dx, dy)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    listener.onRiceReleased(riceId,
                        if (moved) velocityX else 0f, if (moved) velocityY else 0f)
                }
                dragging = false
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // 影子：三层递减的椭圆当柔和阴影，省掉一层离屏缓冲。
        shadowFill.alpha = 26
        canvas.drawOval(RectF(w * .14f, h * .86f, w * .86f, h * .99f), shadowFill)
        shadowFill.alpha = 18
        canvas.drawOval(RectF(w * .08f, h * .82f, w * .92f, h * 1.0f), shadowFill)

        // 碗身：碗口两角往下收成一个圆底。
        path.reset()
        path.moveTo(w * .17f, h * .54f)
        path.quadTo(w * .21f, h * .93f, w * .5f, h * .93f)
        path.quadTo(w * .79f, h * .93f, w * .83f, h * .54f)
        path.close()
        canvas.drawPath(path, bowlFill)
        canvas.drawPath(path, bowlStroke)

        // 碗口：一圈椭圆；里面是空碗的底色，米堆盖在它上面。
        oval.set(w * .17f, h * .46f, w * .83f, h * .62f)
        canvas.drawOval(oval, rimFill)
        oval.set(w * .21f, h * .485f, w * .79f, h * .595f)
        canvas.drawOval(oval, emptyFill)
        oval.set(w * .17f, h * .46f, w * .83f, h * .62f)
        canvas.drawOval(oval, bowlStroke)

        // 米堆：remaining 决定堆多高；吃干净就只剩空碗。
        if (remaining > .02f) {
            val top = h * (.50f - .06f - .17f * remaining)
            riceFill.shader = LinearGradient(0f, top, 0f, h * .56f,
                Color.parseColor("#FFFFFF"), Color.parseColor("#F1EADA"), Shader.TileMode.CLAMP)
            path.reset()
            path.moveTo(w * .20f, h * .535f)
            path.quadTo(w * .5f, top, w * .80f, h * .535f)
            path.quadTo(w * .5f, h * .60f, w * .20f, h * .535f)
            path.close()
            canvas.drawPath(path, riceFill)
            // 几粒米：米堆越少，剩下的粒越少。
            grainFill.alpha = (255 * remaining).toInt().coerceIn(0, 255)
            val grains = (remaining * 5).toInt().coerceIn(0, 5)
            for (index in 0 until grains) {
                val fx = .30f + .10f * index
                val fy = .505f - .035f * remaining * (1f - Math.abs(index - 2) * .25f)
                oval.set(w * fx, h * fy, w * (fx + .06f), h * (fy + .035f))
                canvas.drawOval(oval, grainFill)
            }
        }
    }
}