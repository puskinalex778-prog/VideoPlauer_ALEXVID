package com.sanxvid.player.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import com.sanxvid.player.R
import kotlin.random.Random

/**
 * Nostalgic 1990s/2000s pirate "Camrip" ("Экранка") overlay!
 * Shows a blurred cinema audience silhouette along the bottom of the video,
 * and every 10–20 minutes a viewer randomly stands up from a seat (4 different
 * seat/direction variants across two 6-frame sprite sheets) and walks out across the screen.
 */
class CamripOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var isEnabledMode = false
    private var isVideoPlaying = false

    private var staticAudience: Bitmap? = null
    private var walkSheet1: Bitmap? = null
    private var walkSheet2: Bitmap? = null

    private var activeWalkSheet: Bitmap? = null
    private var activeWalkMirrored = false
    private var isWalkingOut = false
    private var walkStartMs = 0L
    private val walkDurationMs = 4400L // ~4.4s smooth 6-frame stand-up & walk-out

    // Tracks accumulated playback time until next walkout (10..20 minutes)
    private var nextWalkoutRemainingMs = randomIntervalMs()
    private var lastTickMs = 0L

    private val paintA = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val paintB = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val srcA = Rect()
    private val srcB = Rect()
    private val dstRect = RectF()

    private val checkScheduler = object : Runnable {
        override fun run() {
            if (!isEnabledMode) return
            val now = SystemClock.uptimeMillis()
            if (isVideoPlaying && !isWalkingOut) {
                val delta = (now - lastTickMs).coerceIn(0L, 5000L)
                nextWalkoutRemainingMs -= delta
                if (nextWalkoutRemainingMs <= 0L) {
                    triggerWalkoutNow()
                }
            }
            lastTickMs = now
            postDelayed(this, 1000L)
        }
    }

    private val animTick = Runnable {
        if (isEnabledMode && isWalkingOut) {
            invalidate()
        }
    }

    private fun randomIntervalMs(): Long {
        // 10 to 20 minutes in milliseconds
        return Random.nextLong(10L * 60_000L, 20L * 60_000L + 1L)
    }

    fun setCamripEnabled(enabled: Boolean) {
        if (isEnabledMode == enabled) return
        isEnabledMode = enabled
        removeCallbacks(checkScheduler)
        removeCallbacks(animTick)
        if (enabled) {
            loadBitmapsIfNeeded()
            isWalkingOut = false
            nextWalkoutRemainingMs = randomIntervalMs()
            lastTickMs = SystemClock.uptimeMillis()
            visibility = VISIBLE
            invalidate()
            postDelayed(checkScheduler, 1000L)
        } else {
            isWalkingOut = false
            visibility = GONE
            releaseBitmaps()
        }
    }

    fun setVideoPlaying(playing: Boolean) {
        isVideoPlaying = playing
        lastTickMs = SystemClock.uptimeMillis()
    }

    fun triggerWalkoutNow() {
        if (!isEnabledMode) return
        loadBitmapsIfNeeded()
        // Pick among 4 distinct variants: (sheet1 / sheet2) x (normal / mirrored)
        val useSheet2 = Random.nextBoolean()
        activeWalkSheet = if (useSheet2) walkSheet2 else walkSheet1
        activeWalkMirrored = Random.nextBoolean()
        isWalkingOut = true
        walkStartMs = SystemClock.uptimeMillis()
        nextWalkoutRemainingMs = randomIntervalMs()
        invalidate()
    }

    private fun loadBitmapsIfNeeded() {
        val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
        if (staticAudience == null || staticAudience?.isRecycled == true) {
            staticAudience = BitmapFactory.decodeResource(resources, R.drawable.camrip_audience_static, opts)
        }
        if (walkSheet1 == null || walkSheet1?.isRecycled == true) {
            walkSheet1 = BitmapFactory.decodeResource(resources, R.drawable.camrip_walk_1, opts)
        }
        if (walkSheet2 == null || walkSheet2?.isRecycled == true) {
            walkSheet2 = BitmapFactory.decodeResource(resources, R.drawable.camrip_walk_2, opts)
        }
    }

    private fun releaseBitmaps() {
        staticAudience?.recycle()
        staticAudience = null
        walkSheet1?.recycle()
        walkSheet1 = null
        walkSheet2?.recycle()
        walkSheet2 = null
        activeWalkSheet = null
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!isEnabledMode) return

        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        if (isWalkingOut) {
            val sheet = activeWalkSheet
            if (sheet == null || sheet.isRecycled) {
                isWalkingOut = false
            } else {
                val elapsed = SystemClock.uptimeMillis() - walkStartMs
                val progress = elapsed.toFloat() / walkDurationMs.toFloat()
                if (progress >= 1.0f) {
                    isWalkingOut = false
                    drawStaticAudience(canvas, w, h)
                } else {
                    drawWalkoutFrame(canvas, sheet, w, h, progress)
                    postOnAnimation(animTick)
                }
                return
            }
        }

        drawStaticAudience(canvas, w, h)
    }

    private fun drawStaticAudience(canvas: Canvas, w: Float, h: Float) {
        val bmp = staticAudience ?: return
        if (bmp.isRecycled) return
        val drawH = (w * (bmp.height.toFloat() / bmp.width.toFloat())).coerceAtMost(h * 0.30f)
        // Extend 4px below bottom edge so there is never a gap
        dstRect.set(0f, h - drawH, w, h + 4f)
        paintA.alpha = 235
        canvas.drawBitmap(bmp, null, dstRect, paintA)
    }

    private fun drawWalkoutFrame(canvas: Canvas, sheet: Bitmap, w: Float, h: Float, progress: Float) {
        val cw = sheet.width / 3
        val ch = sheet.height / 2
        // Map 0..1 across 6 frames (0..5) with smooth cross-fade between adjacent frames
        val exactFrame = (progress * 5.99f).coerceIn(0f, 5.99f)
        val idxA = exactFrame.toInt().coerceIn(0, 5)
        val idxB = (idxA + 1).coerceAtMost(5)
        val blend = exactFrame - idxA

        setFrameRect(srcA, idxA, cw, ch)
        setFrameRect(srcB, idxB, cw, ch)

        val drawH = (w * (ch.toFloat() / cw.toFloat())).coerceAtMost(h * 0.62f)
        dstRect.set(0f, h - drawH, w, h + 4f)

        canvas.save()
        if (activeWalkMirrored) {
            canvas.scale(-1f, 1f, w * 0.5f, h * 0.5f)
        }
        paintA.alpha = ((1f - blend) * 240f).toInt().coerceIn(0, 240)
        canvas.drawBitmap(sheet, srcA, dstRect, paintA)
        if (idxB != idxA && blend > 0.02f) {
            paintB.alpha = (blend * 240f).toInt().coerceIn(0, 240)
            canvas.drawBitmap(sheet, srcB, dstRect, paintB)
        }
        canvas.restore()
    }

    private fun setFrameRect(rect: Rect, index: Int, cw: Int, ch: Int) {
        val col = index % 3
        val row = index / 3
        rect.set(col * cw, row * ch, (col + 1) * cw, (row + 1) * ch)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(checkScheduler)
        removeCallbacks(animTick)
        releaseBitmaps()
    }
}
