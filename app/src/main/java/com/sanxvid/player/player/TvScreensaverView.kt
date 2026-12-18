package com.sanxvid.player.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import com.sanxvid.player.R
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.random.Random

/**
 * Animated TV Screensaver supporting 3 fun modes:
 * 1) FISH: Grumpy goldfish with popcorn + subtle floating motion + rising aquarium bubbles.
 * 2) BROKEN_ROACH: Transparent cracked glass over the REAL TV screen/paused video + subtle RGB glitch + 12-frame crawling cockroach.
 * 3) CINEMA: Cinema hall showing the REAL paused video/TV screen inside the movie screen under the pause icon + 6-frame animated blinking/sighing Grandma!
 */
class TvScreensaverView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    enum class Mode {
        FISH,
        BROKEN_ROACH,
        CINEMA
    }

    private var mode: Mode = Mode.FISH
    private var isRunning = false
    private var startTimeMs = 0L
    private var lastFrameMs = 0L

    private var bgBitmap: Bitmap? = null
    private var underlaySnapshot: Bitmap? = null
    private var roachSheet: Bitmap? = null
    private var roachCellW = 0
    private var roachCellH = 0
    private var grandmaSheet: Bitmap? = null
    private var grandmaCellW = 0
    private var grandmaCellH = 0

    // Drawing paints & reusable rects
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(120, 0, 0, 0)
    }
    private val bubbleFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(65, 210, 245, 255)
        style = Paint.Style.FILL
    }
    private val bubbleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(135, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }
    private val glitchPaint = Paint().apply {
        style = Paint.Style.FILL
    }
    private val clockPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(195, 255, 255, 255)
        textSize = 42f
        setShadowLayer(8f, 0f, 2f, Color.argb(210, 0, 0, 0))
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(150, 225, 238, 255)
        textSize = 20f
        setShadowLayer(6f, 0f, 2f, Color.argb(210, 0, 0, 0))
    }

    private val srcRect = Rect()
    private val dstRect = RectF()
    private val screenRect = RectF()

    // Aquarium bubbles state
    private data class Bubble(
        var x: Float,
        var y: Float,
        var radius: Float,
        var speedY: Float,
        var phase: Float
    )
    private val bubbles = mutableListOf<Bubble>()

    // Cockroach AI state
    private var roachX = 0f
    private var roachY = 0f
    private var roachAngleDeg = -35f
    private var roachTargetAngleDeg = -35f
    private var roachSpeedPx = 0f
    private var roachPauseUntilMs = 0L
    private var roachNextDecisionMs = 0L
    private var roachAnimPhase = 0f
    private var roachInitialized = false

    // Subtle RGB glitch timing for broken screen
    private var nextGlitchMs = 0L
    private var glitchEndMs = 0L
    private var glitchY = 0f
    private var glitchH = 12f
    private var glitchColor = Color.argb(60, 0, 255, 255)

    // Grandma animation state (6 frames: 0=stare, 1=half-blink, 2=closed-eyes, 3=annoyed, 4=squint, 5=sigh)
    private var grandmaFrame = 0
    private var grandmaNextChangeMs = 0L
    private var grandmaSeqIndex = 0
    private val grandmaScript = intArrayOf(
        0, 0, 0, 1, 2, 1, 0, 0, 4, 4, 3, 3, 1, 2, 1, 5, 5, 5, 4, 0, 0
    )

    private val clockFormat = SimpleDateFormat("HH:mm", Locale.getDefault())

    private val frameTick = Runnable {
        if (isRunning) {
            invalidate()
        }
    }

    /**
     * @param snapshot Optional snapshot of the real paused video / TV screen (used inside the Cinema screen!).
     */
    fun start(selectedMode: Mode, snapshot: Bitmap? = null) {
        stop()
        mode = selectedMode
        underlaySnapshot = snapshot
        isRunning = true
        roachInitialized = false
        startTimeMs = SystemClock.uptimeMillis()
        lastFrameMs = startTimeMs

        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        when (mode) {
            Mode.FISH -> {
                bgBitmap = BitmapFactory.decodeResource(resources, R.drawable.screensaver_fish, opts)
                initBubbles()
            }

            Mode.BROKEN_ROACH -> {
                bgBitmap = BitmapFactory.decodeResource(resources, R.drawable.screensaver_broken_tv, opts)
                roachSheet = BitmapFactory.decodeResource(resources, R.drawable.screensaver_roach_sheet, opts)
                roachSheet?.let { sheet ->
                    roachCellW = sheet.width / 4
                    roachCellH = sheet.height / 3
                }
                nextGlitchMs = startTimeMs + Random.nextLong(1800L, 4500L)
            }

            Mode.CINEMA -> {
                bgBitmap = BitmapFactory.decodeResource(resources, R.drawable.screensaver_cinema_bg, opts)
                grandmaSheet = BitmapFactory.decodeResource(resources, R.drawable.screensaver_grandma_sheet, opts)
                grandmaSheet?.let { sheet ->
                    grandmaCellW = sheet.width / 3
                    grandmaCellH = sheet.height / 2
                }
                grandmaFrame = 0
                grandmaSeqIndex = 0
                grandmaNextChangeMs = startTimeMs + 900L
            }
        }

        visibility = VISIBLE
        alpha = 0f
        animate().alpha(1f).setDuration(350L).start()
        invalidate()
    }

    fun stop() {
        isRunning = false
        removeCallbacks(frameTick)
        visibility = GONE
        bgBitmap?.recycle()
        bgBitmap = null
        underlaySnapshot?.recycle()
        underlaySnapshot = null
        roachSheet?.recycle()
        roachSheet = null
        grandmaSheet?.recycle()
        grandmaSheet = null
        bubbles.clear()
        roachInitialized = false
    }

    private fun initBubbles() {
        bubbles.clear()
        for (i in 0 until 18) {
            bubbles.add(
                Bubble(
                    x = Random.nextFloat(),
                    y = Random.nextFloat(),
                    radius = Random.nextFloat() * 10f + 4f,
                    speedY = Random.nextFloat() * 0.08f + 0.04f,
                    phase = Random.nextFloat() * 6.28f
                )
            )
        }
    }

    private fun initRoachIfNeeded(w: Float, h: Float, now: Long) {
        if (roachInitialized || w <= 0f || h <= 0f) return
        roachInitialized = true
        val edge = Random.nextInt(4)
        when (edge) {
            0 -> { roachX = w * 0.15f; roachY = h * 0.82f; roachAngleDeg = -30f }
            1 -> { roachX = w * 0.85f; roachY = h * 0.25f; roachAngleDeg = 145f }
            2 -> { roachX = w * 0.25f; roachY = h * 0.22f; roachAngleDeg = 35f }
            else -> { roachX = w * 0.78f; roachY = h * 0.78f; roachAngleDeg = -140f }
        }
        roachTargetAngleDeg = roachAngleDeg
        roachSpeedPx = max(w, h) * 0.14f
        roachPauseUntilMs = 0L
        roachNextDecisionMs = now + Random.nextLong(900L, 2200L)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!isRunning) return

        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val now = SystemClock.uptimeMillis()
        val dt = ((now - lastFrameMs).coerceIn(1L, 50L)) / 1000f
        lastFrameMs = now
        val elapsedSec = (now - startTimeMs) / 1000f

        when (mode) {
            Mode.FISH -> {
                canvas.drawColor(Color.BLACK)
                drawFishScene(canvas, w, h, dt, elapsedSec)
            }

            Mode.BROKEN_ROACH -> {
                // DO NOT fill black! Keep view transparent so the REAL TV screen/paused video is visible underneath!
                drawBrokenRoachScene(canvas, w, h, dt, now)
            }

            Mode.CINEMA -> {
                canvas.drawColor(Color.BLACK)
                drawCinemaScene(canvas, w, h, now)
            }
        }

        // Subtle clock & wake hint in bottom-right
        val pad = 28f * resources.displayMetrics.density
        clockPaint.textSize = 28f * resources.displayMetrics.density
        hintPaint.textSize = 12f * resources.displayMetrics.density
        val timeStr = clockFormat.format(Date())
        val timeW = clockPaint.measureText(timeStr)
        canvas.drawText(timeStr, w - pad - timeW, h - pad - 18f * resources.displayMetrics.density, clockPaint)

        val hint = "Нажмите любую кнопку для продолжения"
        val hintW = hintPaint.measureText(hint)
        canvas.drawText(hint, w - pad - hintW, h - pad + 4f * resources.displayMetrics.density, hintPaint)

        postOnAnimation(frameTick)
    }

    private fun computeCenterCropRect(bmpW: Float, bmpH: Float, w: Float, h: Float, extraZoom: Float = 1f, out: RectF) {
        val scale = max(w / bmpW, h / bmpH) * extraZoom
        val drawW = bmpW * scale
        val drawH = bmpH * scale
        val left = (w - drawW) * 0.5f
        val top = (h - drawH) * 0.5f
        out.set(left, top, left + drawW, top + drawH)
    }

    private fun drawFishScene(canvas: Canvas, w: Float, h: Float, dt: Float, elapsedSec: Float) {
        val bmp = bgBitmap
        if (bmp != null && !bmp.isRecycled) {
            val zoom = 1.035f + 0.025f * sin(elapsedSec * 0.45f)
            computeCenterCropRect(bmp.width.toFloat(), bmp.height.toFloat(), w, h, zoom, dstRect)
            canvas.drawBitmap(bmp, null, dstRect, bitmapPaint)
        }

        val density = resources.displayMetrics.density
        for (b in bubbles) {
            b.y -= b.speedY * dt
            if (b.y < -0.05f) {
                b.y = 1.05f
                b.x = Random.nextFloat()
            }
            val wobble = sin(elapsedSec * 2.2f + b.phase) * 0.008f
            val cx = (b.x + wobble) * w
            val cy = b.y * h
            val r = b.radius * density * 0.6f
            canvas.drawCircle(cx, cy, r, bubbleFillPaint)
            canvas.drawCircle(cx, cy, r, bubbleStrokePaint)
        }
    }

    private fun drawCinemaScene(canvas: Canvas, w: Float, h: Float, now: Long) {
        val cinBmp = bgBitmap ?: return
        if (cinBmp.isRecycled) return

        // Compute exact mapped rect of the cinema hall image on screen
        computeCenterCropRect(cinBmp.width.toFloat(), cinBmp.height.toFloat(), w, h, 1.0f, dstRect)
        val mapL = dstRect.left
        val mapT = dstRect.top
        val mapW = dstRect.width()
        val mapH = dstRect.height()

        // 1. Draw the REAL paused video / TV screen inside the cinema screen cutout!
        // Exact measured cutout norm: (0.2285, 0.1372, 0.7705, 0.6476)
        screenRect.set(
            mapL + mapW * 0.225f,
            mapT + mapH * 0.134f,
            mapL + mapW * 0.774f,
            mapT + mapH * 0.651f
        )
        val snap = underlaySnapshot
        if (snap != null && !snap.isRecycled) {
            canvas.save()
            canvas.clipRect(screenRect)
            // Center-crop snapshot cleanly into cinema screen window
            val sw = screenRect.width()
            val sh = screenRect.height()
            val sc = max(sw / snap.width.toFloat(), sh / snap.height.toFloat())
            val dw = snap.width * sc
            val dh = snap.height * sc
            val sl = screenRect.left + (sw - dw) * 0.5f
            val st = screenRect.top + (sh - dh) * 0.5f
            val snapDst = RectF(sl, st, sl + dw, st + dh)
            canvas.drawBitmap(snap, null, snapDst, bitmapPaint)
            canvas.restore()
        } else {
            // Subtle cinema dark glow fallback if snapshot unavailable
            glitchPaint.color = Color.rgb(22, 28, 38)
            canvas.drawRect(screenRect, glitchPaint)
        }

        // 2. Draw cinema hall overlay (curtains, pause icon over screen, seats, audience)
        canvas.drawBitmap(cinBmp, null, dstRect, bitmapPaint)

        // 3. Draw 6-frame animated blinking/sighing Grandma right over her seat!
        val gSheet = grandmaSheet
        if (gSheet != null && !gSheet.isRecycled && grandmaCellW > 0 && grandmaCellH > 0) {
            if (now >= grandmaNextChangeMs) {
                grandmaSeqIndex = (grandmaSeqIndex + 1) % grandmaScript.size
                grandmaFrame = grandmaScript[grandmaSeqIndex]
                val delay = when (grandmaFrame) {
                    1, 2 -> 130L // Quick natural blink
                    5 -> 750L    // Exasperated sigh
                    else -> Random.nextLong(550L, 1200L)
                }
                grandmaNextChangeMs = now + delay
            }

            val col = grandmaFrame % 3
            val row = grandmaFrame / 3
            srcRect.set(
                col * grandmaCellW,
                row * grandmaCellH,
                (col + 1) * grandmaCellW,
                (row + 1) * grandmaCellH
            )
            // Exact template-matched normalized rect: left=0.4648, top=0.5330, right=0.7441, bottom=0.9983
            screenRect.set(
                mapL + mapW * 0.4648f,
                mapT + mapH * 0.5330f,
                mapL + mapW * 0.7441f,
                mapT + mapH * 0.9983f
            )
            canvas.drawBitmap(gSheet, srcRect, screenRect, bitmapPaint)
        }
    }

    private fun drawBrokenRoachScene(canvas: Canvas, w: Float, h: Float, dt: Float, now: Long) {
        val bmp = bgBitmap
        if (bmp != null && !bmp.isRecycled) {
            computeCenterCropRect(bmp.width.toFloat(), bmp.height.toFloat(), w, h, 1.0f, dstRect)
            canvas.drawBitmap(bmp, null, dstRect, bitmapPaint)
        }

        // Occasional subtle RGB glitch bar
        if (now >= nextGlitchMs && now > glitchEndMs) {
            glitchEndMs = now + Random.nextLong(70L, 180L)
            nextGlitchMs = glitchEndMs + Random.nextLong(2200L, 6000L)
            glitchY = Random.nextFloat() * h
            glitchH = Random.nextFloat() * 14f + 4f
            glitchColor = when (Random.nextInt(3)) {
                0 -> Color.argb(50, 0, 230, 255)
                1 -> Color.argb(50, 255, 0, 180)
                else -> Color.argb(42, 80, 255, 120)
            }
        }
        if (now <= glitchEndMs) {
            glitchPaint.color = glitchColor
            canvas.drawRect(0f, glitchY, w, glitchY + glitchH, glitchPaint)
        }

        // Update & draw crawling cockroach
        val sheet = roachSheet
        if (sheet == null || sheet.isRecycled || roachCellW <= 0 || roachCellH <= 0) return

        initRoachIfNeeded(w, h, now)

        val isPaused = now < roachPauseUntilMs
        val maxDim = max(w, h)
        val roachSize = (maxDim * 0.145f).coerceIn(110f, 240f)
        val margin = roachSize * 0.55f

        if (!isPaused) {
            if (now >= roachNextDecisionMs) {
                val roll = Random.nextFloat()
                when {
                    roll < 0.24f -> {
                        roachPauseUntilMs = now + Random.nextLong(500L, 1600L)
                        roachNextDecisionMs = roachPauseUntilMs + Random.nextLong(800L, 2000L)
                    }

                    roll < 0.65f -> {
                        roachTargetAngleDeg += Random.nextFloat() * 110f - 55f
                        roachSpeedPx = maxDim * (Random.nextFloat() * 0.14f + 0.11f)
                        roachNextDecisionMs = now + Random.nextLong(650L, 1800L)
                    }

                    else -> {
                        roachTargetAngleDeg += Random.nextFloat() * 40f - 20f
                        roachSpeedPx = maxDim * (Random.nextFloat() * 0.12f + 0.18f)
                        roachNextDecisionMs = now + Random.nextLong(500L, 1300L)
                    }
                }
            }

            if (roachX < margin || roachX > w - margin || roachY < margin || roachY > h - margin) {
                val toCenter = Math.toDegrees(
                    atan2((h * 0.5f - roachY).toDouble(), (w * 0.5f - roachX).toDouble())
                ).toFloat()
                roachTargetAngleDeg = toCenter + (Random.nextFloat() * 50f - 25f)
            }

            var diff = ((roachTargetAngleDeg - roachAngleDeg + 540f) % 360f) - 180f
            val turnStep = 260f * dt
            diff = diff.coerceIn(-turnStep, turnStep)
            roachAngleDeg += diff

            val rad = Math.toRadians(roachAngleDeg.toDouble())
            roachX += (cos(rad) * roachSpeedPx * dt).toFloat()
            roachY += (sin(rad) * roachSpeedPx * dt).toFloat()

            val fpsRate = (roachSpeedPx / (maxDim * 0.011f)).coerceIn(10f, 26f)
            roachAnimPhase = (roachAnimPhase + fpsRate * dt) % 12f
        }
        // When paused, keep the current frame frozen so legs stop completely (no stomping in place).

        val frameIndex = roachAnimPhase.toInt().coerceIn(0, 11)
        val col = frameIndex % 4
        val row = frameIndex / 4
        srcRect.set(
            col * roachCellW,
            row * roachCellH,
            (col + 1) * roachCellW,
            (row + 1) * roachCellH
        )

        canvas.save()
        canvas.translate(roachX + 6f, roachY + 10f)
        canvas.rotate(roachAngleDeg)
        canvas.drawOval(
            -roachSize * 0.28f,
            -roachSize * 0.16f,
            roachSize * 0.24f,
            roachSize * 0.16f,
            shadowPaint
        )
        canvas.restore()

        canvas.save()
        canvas.translate(roachX, roachY)
        canvas.rotate(roachAngleDeg + 45f)
        val half = roachSize * 0.5f
        dstRect.set(-half, -half, half, half)
        canvas.drawBitmap(sheet, srcRect, dstRect, bitmapPaint)
        canvas.restore()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        stop()
    }
}
