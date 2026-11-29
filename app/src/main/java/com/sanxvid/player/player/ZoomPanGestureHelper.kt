package com.sanxvid.player.player

import android.animation.ValueAnimator
import android.content.Context
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.max

/**
 * Dedicated high-precision Zoom & Pan gesture controller active only in Zoom Mode.
 * - Up to 12.0x magnification for reading tiny background text / inspecting film details
 * - Simultaneous two-finger pinch-zoom + pan around focal point
 * - Zero jump when transitioning from two fingers to one finger
 * - Smooth animated double-tap cycle: 1x -> 3x -> 6x -> 1x
 * - Direct normalized navigation API for the live Zoom Mini-Map
 */
class ZoomPanGestureHelper(
    context: Context,
    private val containerView: View,
    private val videoView: View,
    private val callback: Callback
) : View.OnTouchListener {

    interface Callback {
        fun onTransformChanged(
            scale: Float,
            translationX: Float,
            translationY: Float,
            normLeft: Float,
            normTop: Float,
            normWidth: Float,
            normHeight: Float
        )
        fun onSingleTap()
    }

    companion object {
        const val MIN_SCALE = 1.0f
        const val MAX_SCALE = 12.0f
    }

    var scale: Float = 1.0f
        private set
    var translationX: Float = 0f
        private set
    var translationY: Float = 0f
        private set
    var mirrored: Boolean = false
        private set

    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var isScaling = false
    private var needsPointerResync = false
    private var prevFocusX = 0f
    private var prevFocusY = 0f
    private var activeAnimator: ValueAnimator? = null

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                cancelAnimation()
                isScaling = true
                prevFocusX = detector.focusX
                prevFocusY = detector.focusY
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val factor = detector.scaleFactor
                if (!factor.isFinite() || factor <= 0f) return false

                // 1. Two-finger simultaneous pan
                val focusDx = detector.focusX - prevFocusX
                val focusDy = detector.focusY - prevFocusY
                translationX += focusDx
                translationY += focusDy
                prevFocusX = detector.focusX
                prevFocusY = detector.focusY

                // 2. Focal zoom around current pinch center
                val prevScale = scale
                val newScale = (scale * factor).coerceIn(MIN_SCALE, MAX_SCALE)
                val appliedFactor = newScale / prevScale

                val cx = containerView.width * 0.5f
                val cy = containerView.height * 0.5f
                val focusOffsetX = detector.focusX - cx
                val focusOffsetY = detector.focusY - cy

                translationX = (translationX - focusOffsetX) * appliedFactor + focusOffsetX
                translationY = (translationY - focusOffsetY) * appliedFactor + focusOffsetY
                scale = newScale

                applyTransform()
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) {
                isScaling = false
                needsPointerResync = true
            }
        }
    )

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                callback.onSingleTap()
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                when {
                    scale < 2.2f -> animateZoomToPoint(targetScale = 3.0f, focusX = e.x, focusY = e.y)
                    scale < 5.2f -> animateZoomToPoint(targetScale = 6.0f, focusX = e.x, focusY = e.y)
                    else -> animateTo(MIN_SCALE, 0f, 0f)
                }
                return true
            }
        }
    )

    fun zoomBy(factor: Float) {
        val targetScale = (scale * factor).coerceIn(MIN_SCALE, MAX_SCALE)
        zoomToScale(targetScale)
    }

    fun zoomToScale(targetScale: Float, animate: Boolean = true) {
        val clamped = targetScale.coerceIn(MIN_SCALE, MAX_SCALE)
        val ratio = clamped / scale
        val targetTx = if (clamped <= MIN_SCALE + 0.01f) 0f else translationX * ratio
        val targetTy = if (clamped <= MIN_SCALE + 0.01f) 0f else translationY * ratio
        if (animate) {
            animateTo(clamped, targetTx, targetTy)
        } else {
            cancelAnimation()
            scale = clamped
            translationX = targetTx
            translationY = targetTy
            applyTransform()
        }
    }

    fun animateZoomToPoint(targetScale: Float, focusX: Float, focusY: Float) {
        val newScale = targetScale.coerceIn(MIN_SCALE, MAX_SCALE)
        val applied = newScale / scale

        val cx = containerView.width * 0.5f
        val cy = containerView.height * 0.5f
        val focusOffsetX = focusX - cx
        val focusOffsetY = focusY - cy

        val targetTx = (translationX - focusOffsetX) * applied + focusOffsetX
        val targetTy = (translationY - focusOffsetY) * applied + focusOffsetY
        animateTo(newScale, targetTx, targetTy)
    }

    /**
     * Pans the zoomed viewport so normalized point (normX, normY) in [0..1] is centered.
     * Used by the interactive Zoom Mini-Map.
     */
    fun panToNormalizedCenter(normX: Float, normY: Float) {
        if (scale <= MIN_SCALE + 0.01f) return
        cancelAnimation()
        val vw = videoView.width.toFloat()
        val vh = videoView.height.toFloat()
        if (vw <= 0f || vh <= 0f) return

        translationX = (0.5f - normX.coerceIn(0f, 1f)) * vw * scale
        translationY = (0.5f - normY.coerceIn(0f, 1f)) * vh * scale
        applyTransform()
    }

    fun setMirrored(enabled: Boolean) {
        mirrored = enabled
        applyTransform()
    }

    fun reset(animate: Boolean = false) {
        if (animate && scale > MIN_SCALE + 0.01f) {
            animateTo(MIN_SCALE, 0f, 0f)
        } else {
            cancelAnimation()
            scale = MIN_SCALE
            translationX = 0f
            translationY = 0f
            applyTransform()
        }
    }

    private fun animateTo(targetScale: Float, targetTx: Float, targetTy: Float) {
        cancelAnimation()
        val startScale = scale
        val startTx = translationX
        val startTy = translationY

        activeAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 210L
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener { anim ->
                val t = anim.animatedValue as Float
                scale = startScale + (targetScale - startScale) * t
                translationX = startTx + (targetTx - startTx) * t
                translationY = startTy + (targetTy - startTy) * t
                applyTransform()
            }
            start()
        }
    }

    private fun cancelAnimation() {
        activeAnimator?.cancel()
        activeAnimator = null
    }

    private fun clampTranslation() {
        if (scale <= MIN_SCALE + 0.001f) {
            translationX = 0f
            translationY = 0f
            return
        }
        val vw = videoView.width.toFloat()
        val vh = videoView.height.toFloat()
        if (vw <= 0f || vh <= 0f) return

        val maxDx = max(0f, (vw * (scale - 1f)) * 0.5f)
        val maxDy = max(0f, (vh * (scale - 1f)) * 0.5f)
        translationX = translationX.coerceIn(-maxDx, maxDx)
        translationY = translationY.coerceIn(-maxDy, maxDy)
    }

    private fun applyTransform() {
        clampTranslation()
        val vw = videoView.width.toFloat()
        val vh = videoView.height.toFloat()

        videoView.pivotX = vw * 0.5f
        videoView.pivotY = vh * 0.5f
        videoView.scaleX = if (mirrored) -scale else scale
        videoView.scaleY = scale
        videoView.translationX = translationX
        videoView.translationY = translationY

        // Compute normalized visible viewport rectangle in [0..1] for the Mini-Map
        val normW = (1f / scale).coerceIn(0.05f, 1f)
        val normH = (1f / scale).coerceIn(0.05f, 1f)
        val centerX = if (vw > 0f) 0.5f - translationX / (vw * scale) else 0.5f
        val centerY = if (vh > 0f) 0.5f - translationY / (vh * scale) else 0.5f
        val normLeft = (centerX - normW * 0.5f).coerceIn(0f, 1f - normW)
        val normTop = (centerY - normH * 0.5f).coerceIn(0f, 1f - normH)

        callback.onTransformChanged(scale, translationX, translationY, normLeft, normTop, normW, normH)
    }

    override fun onTouch(v: View, event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelAnimation()
                activePointerId = event.getPointerId(0)
                lastTouchX = event.x
                lastTouchY = event.y
                needsPointerResync = false
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                cancelAnimation()
                needsPointerResync = true
            }

            MotionEvent.ACTION_MOVE -> {
                if (isScaling || event.pointerCount > 1) {
                    needsPointerResync = true
                    return true
                }
                if (scale > MIN_SCALE + 0.01f && activePointerId != MotionEvent.INVALID_POINTER_ID) {
                    val pointerIndex = event.findPointerIndex(activePointerId)
                    if (pointerIndex >= 0) {
                        val x = event.getX(pointerIndex)
                        val y = event.getY(pointerIndex)
                        if (needsPointerResync) {
                            lastTouchX = x
                            lastTouchY = y
                            needsPointerResync = false
                        } else {
                            val dx = x - lastTouchX
                            val dy = y - lastTouchY
                            translationX += dx
                            translationY += dy
                            lastTouchX = x
                            lastTouchY = y
                            applyTransform()
                        }
                    }
                }
            }

            MotionEvent.ACTION_POINTER_UP -> {
                val liftedIndex = event.actionIndex
                val liftedId = event.getPointerId(liftedIndex)
                val remainingIndex = if (liftedIndex == 0) 1 else 0
                if (remainingIndex < event.pointerCount) {
                    if (liftedId == activePointerId) {
                        activePointerId = event.getPointerId(remainingIndex)
                    }
                    val activeIdx = event.findPointerIndex(activePointerId)
                    if (activeIdx >= 0) {
                        lastTouchX = event.getX(activeIdx)
                        lastTouchY = event.getY(activeIdx)
                    }
                } else {
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                }
                needsPointerResync = true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                activePointerId = MotionEvent.INVALID_POINTER_ID
                needsPointerResync = false
            }
        }
        return true
    }
}
