package com.sanxvid.player.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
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
 * Animated TV Screensaver supporting two fun modes:
 * 1) FISH: Grumpy goldfish with popcorn + subtle floating motion + rising aquarium bubbles.
 * 2) BROKEN_ROACH: Cracked TV screen with subtle RGB glitch flicker + animated 12-frame crawling cockroach.
 */
class TvScreensaverView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    enum class Mode {
        FISH,
        BROKEN_ROACH
    }

    private var mode: Mode = Mode.FISH
    private var isRunning = false
    private var startTimeMs = 0L
    private var lastFrameMs = 0L

    private var bgBitmap: Bitmap? = null
    private var roachSheet: Bitmap? = null
    private var roachCellW = 0
    private var roachCellH = 0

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
        color = Color.argb(190, 255, 255, 255)
        textSize = 42f
        setShadowLayer(8f, 0f, 2f, Color.argb(200, 0, 0, 0))
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(145, 220, 235, 255)
        textSize = 20f
        setShadowLayer(6f, 0f, 2f, Color.argb(200, 0, 0, 0))
    }

    private val srcRect = Rect()
    private val dstRect = RectF()
    private val roachMatrix = Matrix()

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

    private val clockFormat = SimpleDateFormat("HH:mm", Locale.getDefault())

    private val frameTick = Runnable {
        if (isRunning) {
            invalidate()
        }
    }

    fun start(selectedMode: Mode) {
        stop()
        mode = selectedMode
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
        roachSheet?.recycle()
        roachSheet = null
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
        // Spawn from an edge crawling inward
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

        canvas.drawColor(Color.BLACK)

        when (mode) {
            Mode.FISH -> drawFishScene(canvas, w, h, dt, elapsedSec)
            Mode.BROKEN_ROACH -> drawBrokenRoachScene(canvas, w, h, dt, now)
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

    private fun drawCenterCropBitmap(canvas: Canvas, bmp: Bitmap, w: Float, h: Float, extraZoom: Float = 1f) {
        val scale = max(w / bmp.width.toFloat(), h / bmp.height.toFloat()) * extraZoom
        val drawW = bmp.width * scale
        val drawH = bmp.height * scale
        val left = (w - drawW) * 0.5f
        val top = (h - drawH) * 0.5f
        dstRect.set(left, top, left + drawW, top + drawH)
        canvas.drawBitmap(bmp, null, dstRect, bitmapPaint)
    }

    private fun drawFishScene(canvas: Canvas, w: Float, h: Float, dt: Float, elapsedSec: Float) {
        val bmp = bgBitmap
        if (bmp != null && !bmp.isRecycled) {
            // Gentle slow breathing zoom (1.01x .. 1.06x)
            val zoom = 1.035f + 0.025f * sin(elapsedSec * 0.45f)
            drawCenterCropBitmap(canvas, bmp, w, h, zoom)
        }

        // Rising animated bubbles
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

    private fun drawBrokenRoachScene(canvas: Canvas, w: Float, h: Float, dt: Float, now: Long) {
        val bmp = bgBitmap
        if (bmp != null && !bmp.isRecycled) {
            drawCenterCropBitmap(canvas, bmp, w, h, 1.0f)
        }

        // Occasional subtle RGB glitch bar
        if (now >= nextGlitchMs && now > glitchEndMs) {
            glitchEndMs = now + Random.nextLong(70L, 180L)
            nextGlitchMs = glitchEndMs + Random.nextLong(2200L, 6000L)
            glitchY = Random.nextFloat() * h
            glitchH = Random.nextFloat() * 16f + 4f
            glitchColor = when (Random.nextInt(3)) {
                0 -> Color.argb(55, 0, 230, 255)
                1 -> Color.argb(55, 255, 0, 180)
                else -> Color.argb(45, 80, 255, 120)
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
            // Make natural bug decisions (sudden turns, short stops, speed bursts)
            if (now >= roachNextDecisionMs) {
                val roll = Random.nextFloat()
                when {
                    roll < 0.24f -> {
                        // Brief cautious freeze (twitching antennae!)
                        roachPauseUntilMs = now + Random.nextLong(500L, 1600L)
                        roachNextDecisionMs = roachPauseUntilMs + Random.nextLong(800L, 2000L)
                    }

                    roll < 0.65f -> {
                        // Sharp curious turn + burst
                        roachTargetAngleDeg += Random.nextFloat() * 110f - 55f
                        roachSpeedPx = maxDim * (Random.nextFloat() * 0.14f + 0.11f)
                        roachNextDecisionMs = now + Random.nextLong(650L, 1800L)
                    }

                    else -> {
                        // Fast scurry
                        roachTargetAngleDeg += Random.nextFloat() * 40f - 20f
                        roachSpeedPx = maxDim * (Random.nextFloat() * 0.12f + 0.18f)
                        roachNextDecisionMs = now + Random.nextLong(500L, 1300L)
                    }
                }
            }

            // Steer smoothly back toward center if approaching screen edges
            if (roachX < margin || roachX > w - margin || roachY < margin || roachY > h - margin) {
                val toCenter = Math.toDegrees(
                    atan2((h * 0.5f - roachY).toDouble(), (w * 0.5f - roachX).toDouble())
                ).toFloat()
                roachTargetAngleDeg = toCenter + (Random.nextFloat() * 50f - 25f)
            }

            // Smooth angular interpolation
            var diff = ((roachTargetAngleDeg - roachAngleDeg + 540f) % 360f) - 180f
            val turnStep = 260f * dt
            diff = diff.coerceIn(-turnStep, turnStep)
            roachAngleDeg += diff

            val rad = Math.toRadians(roachAngleDeg.toDouble())
            roachX += (cos(rad) * roachSpeedPx * dt).toFloat()
            roachY += (sin(rad) * roachSpeedPx * dt).toFloat()

            // Advance 12-frame walking cycle proportional to speed
            val fpsRate = (roachSpeedPx / (maxDim * 0.011f)).coerceIn(10f, 26f)
            roachAnimPhase = (roachAnimPhase + fpsRate * dt) % 12f
        } else {
            // While paused, gently cycle frames 9..11 (antennae twitching)
            roachAnimPhase = 9f + ((now / 180L) % 3L).toFloat()
        }

        val frameIndex = roachAnimPhase.toInt().coerceIn(0, 11)
        val col = frameIndex % 4
        val row = frameIndex / 4
        srcRect.set(
            col * roachCellW,
            row * roachCellH,
            (col + 1) * roachCellW,
            (row + 1) * roachCellH
        )

        // Soft shadow underneath the cockroach so it looks 3D on the glass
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

        // Draw animated roach sprite rotated to match heading (sprite naturally points -45 deg up-right)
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
