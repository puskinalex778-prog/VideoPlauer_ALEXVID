package com.sanxvid.player.player

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import java.util.Locale

/**
 * Interactive translucent Mini-Map shown in Zoom Mode (when scale > 1.15x).
 * Displays where the currently zoomed viewport sits inside the full video frame,
 * and allows dragging directly on the map to pan across high-magnification frames.
 */
class ZoomMinimapView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var onNavigateListener: ((normX: Float, normY: Float) -> Unit)? = null

    private var normLeft = 0f
    private var normTop = 0f
    private var normWidth = 1f
    private var normHeight = 1f
    private var currentScale = 1f

    private val density = resources.displayMetrics.density
    private val cornerRadius = 8f * density
    private val pad = 5f * density

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(195, 11, 16, 26)
        style = Paint.Style.FILL
    }

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(130, 155, 168, 192)
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * density
    }

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(45, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = 0.8f * density
    }

    private val viewportFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(65, 0, 229, 204)
        style = Paint.Style.FILL
    }

    private val viewportStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0, 229, 204)
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
    }

    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0, 229, 204)
        textSize = 10f * density
        isFakeBoldText = true
    }

    private val bgRect = RectF()
    private val frameRect = RectF()
    private val vpRect = RectF()

    fun updateViewport(scale: Float, left: Float, top: Float, width: Float, height: Float) {
        currentScale = scale
        normLeft = left.coerceIn(0f, 1f)
        normTop = top.coerceIn(0f, 1f)
        normWidth = width.coerceIn(0.04f, 1f)
        normHeight = height.coerceIn(0.04f, 1f)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        bgRect.set(1f, 1f, w - 1f, h - 1f)
        canvas.drawRoundRect(bgRect, cornerRadius, cornerRadius, bgPaint)
        canvas.drawRoundRect(bgRect, cornerRadius, cornerRadius, borderPaint)

        frameRect.set(pad, pad, w - pad, h - pad)
        val fw = frameRect.width()
        val fh = frameRect.height()

        // Rule-of-thirds reference grid
        canvas.drawLine(frameRect.left + fw / 3f, frameRect.top, frameRect.left + fw / 3f, frameRect.bottom, gridPaint)
        canvas.drawLine(frameRect.left + 2f * fw / 3f, frameRect.top, frameRect.left + 2f * fw / 3f, frameRect.bottom, gridPaint)
        canvas.drawLine(frameRect.left, frameRect.top + fh / 3f, frameRect.right, frameRect.top + fh / 3f, gridPaint)
        canvas.drawLine(frameRect.left, frameRect.top + 2f * fh / 3f, frameRect.right, frameRect.top + 2f * fh / 3f, gridPaint)

        // Active zoomed viewport indicator
        vpRect.set(
            frameRect.left + normLeft * fw,
            frameRect.top + normTop * fh,
            frameRect.left + (normLeft + normWidth) * fw,
            frameRect.top + (normTop + normHeight) * fh
        )
        canvas.drawRoundRect(vpRect, 3f * density, 3f * density, viewportFillPaint)
        canvas.drawRoundRect(vpRect, 3f * density, 3f * density, viewportStrokePaint)

        val label = String.format(Locale.US, "%.1fx", currentScale)
        canvas.drawText(label, frameRect.left + 3f * density, frameRect.bottom - 3f * density, labelPaint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                val fw = (width - pad * 2f).coerceAtLeast(1f)
                val fh = (height - pad * 2f).coerceAtLeast(1f)
                val nx = ((event.x - pad) / fw).coerceIn(0f, 1f)
                val ny = ((event.y - pad) / fh).coerceIn(0f, 1f)
                onNavigateListener?.invoke(nx, ny)
                return true
            }
        }
        return true
    }
}
