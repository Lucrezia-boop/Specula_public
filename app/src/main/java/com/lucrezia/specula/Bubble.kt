package com.lucrezia.specula

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import java.util.Locale
import kotlin.math.abs

/** Minimal shape icons for the overlay buttons. */
class IconView(ctx: Context, private val type: Type, color: Int) : View(ctx) {
    enum class Type { RECORD, STOP, PAUSE, PLAY }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.FILL
    }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        val w = width.toFloat()
        val h = height.toFloat()
        when (type) {
            Type.RECORD -> c.drawCircle(w / 2f, h / 2f, w * 0.42f, paint)
            Type.STOP -> c.drawRoundRect(
                w * 0.14f, h * 0.14f, w * 0.86f, h * 0.86f, w * 0.12f, w * 0.12f, paint
            )
            Type.PAUSE -> {
                c.drawRoundRect(w * 0.18f, h * 0.08f, w * 0.42f, h * 0.92f, w * 0.06f, w * 0.06f, paint)
                c.drawRoundRect(w * 0.58f, h * 0.08f, w * 0.82f, h * 0.92f, w * 0.06f, w * 0.06f, paint)
            }
            Type.PLAY -> {
                val p = Path()
                p.moveTo(w * 0.22f, h * 0.08f)
                p.lineTo(w * 0.92f, h * 0.5f)
                p.lineTo(w * 0.22f, h * 0.92f)
                p.close()
                c.drawPath(p, paint)
            }
        }
    }
}

/**
 * Draggable floating dot. Tapping it expands, in place, into the
 * record / pause / stop cluster. Colors come from the system palette with
 * lowered opacity so the overlay stays discreet over recorded content.
 */
class Bubble(private val ctx: Context, private val listener: Listener) {

    interface Listener {
        fun onRecord()
        fun onPause()
        fun onResume()
        fun onStop()
    }

    enum class State { IDLE, RECORDING, PAUSED, FINISHING }

    private val wm = ctx.getSystemService(WindowManager::class.java)
    private val density = ctx.resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * density).toInt()

    private var state = State.IDLE
    private var expandedMode = false
    private var added = false

    private val accent: Int =
        if (Build.VERSION.SDK_INT >= 31) ctx.getColor(android.R.color.system_accent1_500)
        else 0xFF56607A.toInt()
    private val onAccent: Int =
        if (Build.VERSION.SDK_INT >= 31) ctx.getColor(android.R.color.system_accent1_50)
        else 0xFFF2F2F6.toInt()
    private val accentTranslucent: Int = (0xB4 shl 24) or (accent and 0xFFFFFF)
    private val buttonTint: Int = (0x40 shl 24) or (onAccent and 0xFFFFFF)

    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        x = dp(12)
        y = ctx.resources.displayMetrics.heightPixels / 3
    }

    private val root = FrameLayout(ctx)
    private val dot = TextView(ctx)
    private val menu = LinearLayout(ctx)

    init {
        dot.gravity = Gravity.CENTER
        dot.text = "S"
        dot.setTextColor(onAccent)
        dot.textSize = 13f
        try {
            dot.typeface = ResourcesCompat.getFont(ctx, R.font.rubik)
        } catch (e: Exception) {
        }
        dot.background = oval(accentTranslucent)
        dot.layoutParams = FrameLayout.LayoutParams(dp(56), dp(56))
        dot.setOnTouchListener(DragTapListener {
            if (state != State.FINISHING) toggleExpand(true)
        })

        menu.orientation = LinearLayout.HORIZONTAL
        menu.setPadding(dp(8), dp(8), dp(8), dp(8))
        menu.background = pill(accentTranslucent)
        menu.visibility = View.GONE
        menu.setOnTouchListener(DragTapListener { })

        root.addView(dot)
        root.addView(menu)
        root.setOnTouchListener { _, ev ->
            if (ev.actionMasked == MotionEvent.ACTION_OUTSIDE && expandedMode) {
                toggleExpand(false)
                true
            } else {
                false
            }
        }
        refreshMenu()
    }

    private fun oval(color: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }

    private fun pill(color: Int) = GradientDrawable().apply {
        cornerRadius = dp(30).toFloat()
        setColor(color)
    }

    private fun circleButton(type: IconView.Type, onClick: () -> Unit): FrameLayout {
        val f = FrameLayout(ctx)
        val lp = LinearLayout.LayoutParams(dp(44), dp(44))
        lp.setMargins(dp(4), 0, dp(4), 0)
        f.layoutParams = lp
        f.background = oval(buttonTint)
        val icon = IconView(ctx, type, onAccent)
        val ilp = FrameLayout.LayoutParams(dp(18), dp(18))
        ilp.gravity = Gravity.CENTER
        icon.layoutParams = ilp
        f.addView(icon)
        f.setOnClickListener { onClick() }
        return f
    }

    private fun refreshMenu() {
        menu.removeAllViews()
        when (state) {
            State.IDLE -> {
                menu.addView(circleButton(IconView.Type.RECORD) {
                    toggleExpand(false)
                    listener.onRecord()
                })
                menu.addView(circleButton(IconView.Type.STOP) {
                    toggleExpand(false)
                    listener.onStop()
                })
            }
            State.RECORDING -> {
                menu.addView(circleButton(IconView.Type.PAUSE) {
                    toggleExpand(false)
                    listener.onPause()
                })
                menu.addView(circleButton(IconView.Type.STOP) {
                    toggleExpand(false)
                    listener.onStop()
                })
            }
            State.PAUSED -> {
                menu.addView(circleButton(IconView.Type.PLAY) {
                    toggleExpand(false)
                    listener.onResume()
                })
                menu.addView(circleButton(IconView.Type.STOP) {
                    toggleExpand(false)
                    listener.onStop()
                })
            }
            State.FINISHING -> {
                // no controls while the file is being finalized
            }
        }
    }

    fun setState(s: State) {
        state = s
        refreshMenu()
        when (s) {
            State.IDLE -> dot.text = "S"
            State.FINISHING -> {
                toggleExpand(false)
                dot.text = "..."
            }
            else -> {
                // timer text arrives via updateTime
            }
        }
    }

    fun updateTime(us: Long) {
        if (state == State.RECORDING || state == State.PAUSED) {
            val s = us / 1_000_000L
            dot.text = String.format(Locale.US, "%d:%02d", s / 60, s % 60)
        }
    }

    private fun toggleExpand(expand: Boolean) {
        expandedMode = expand
        dot.visibility = if (expand) View.GONE else View.VISIBLE
        menu.visibility = if (expand) View.VISIBLE else View.GONE
        if (expand) refreshMenu()
    }

    /**
     * After a rotation the previous x/y can lie outside the new screen,
     * leaving the controls unreachable. Pulls the bubble back into view.
     */
    fun clampToScreen() {
        try {
            val b = wm.maximumWindowMetrics.bounds
            val w = if (root.width > 0) root.width else 1
            val h = if (root.height > 0) root.height else 1
            params.x = params.x.coerceIn(0, (b.width() - w).coerceAtLeast(0))
            params.y = params.y.coerceIn(0, (b.height() - h).coerceAtLeast(0))
            wm.updateViewLayout(root, params)
        } catch (e: Exception) {
        }
    }

    fun show() {
        if (added) return
        try {
            wm.addView(root, params)
            added = true
        } catch (e: Exception) {
        }
    }

    fun hide() {
        if (!added) return
        try {
            wm.removeViewImmediate(root)
        } catch (e: Exception) {
        }
        added = false
    }

    /** Drag to reposition; a still tap fires [onTap]. */
    private inner class DragTapListener(private val onTap: () -> Unit) : View.OnTouchListener {
        private var downX = 0f
        private var downY = 0f
        private var startX = 0
        private var startY = 0
        private var moved = false
        private val slop = ViewConfiguration.get(ctx).scaledTouchSlop

        override fun onTouch(v: View, ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX
                    downY = ev.rawY
                    startX = params.x
                    startY = params.y
                    moved = false
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downX
                    val dy = ev.rawY - downY
                    if (abs(dx) > slop || abs(dy) > slop) moved = true
                    if (moved) {
                        params.x = (startX + dx).toInt()
                        params.y = (startY + dy).toInt()
                        try {
                            wm.updateViewLayout(root, params)
                        } catch (e: Exception) {
                        }
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        v.performClick()
                        onTap()
                    }
                    return true
                }
            }
            return false
        }
    }
}
