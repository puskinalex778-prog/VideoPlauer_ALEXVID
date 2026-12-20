package com.sanxvid.player.player

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * 60 FPS real-time Audio / Media Visualizer with 2 vibrant styles:
 * 1) NEON_SPECTRUM: 40 glowing cyan-violet-magenta equalizer bars, mirror reflection, and dual sine wave ribbons.
 * 2) COSMIC_WARP: 3D hyperdrive starfield + pulsing neon plasma energy ring.
 */
class AudioVisualizerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    enum class Style {
        OFF,
        NEON_SPECTRUM,
        COSMIC_WARP
    }

    private var style: Style = Style.OFF
    private var isPlaying = false
    private var startMs = 0L
    private var lastFrameMs = 0L

    // Spectrum state (40 smoothed bands)
    private val bandCount = 40
    private val bandLevels = FloatArray(bandCount)
    private val bandPeaks = FloatArray(bandCount)
    private val bandPhases = FloatArray(bandCount) { Random.nextFloat() * 6.28f }
    private val bandFreqs = FloatArray(bandCount) { 1.6f + Random.nextFloat() * 4.5f }

    // 3D Starfield state for Cosmic Warp
    private data class Star(var x: Float, var y: Float, var z: Float, var color: Int)
    private val stars = mutableListOf<Star>()

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val peakPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(230, 255, 255, 255)
    }
    private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val starPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    private val wavePath = Path()
    private val barRect = RectF()
    private var lastGradH = -1f
    private var barShader: LinearGradient? = null

    private val frameTick = Runnable {
        if (style != Style.OFF) {
            invalidate()
        }
    }

    fun setVisualizerStyle(newStyle: Style) {
        if (style == newStyle) return
        style = newStyle
        removeCallbacks(frameTick)
        if (style == Style.OFF) {
            visibility = GONE
            return
        }
        startMs = SystemClock.uptimeMillis()
        lastFrameMs = startMs
        if (style == Style.COSMIC_WARP && stars.isEmpty()) {
            initStars()
        }
        visibility = VISIBLE
        invalidate()
    }

    fun setPlaying(playing: Boolean) {
        isPlaying = playing
    }

    private fun initStars() {
        stars.clear()
        val palette = intArrayOf(
            Color.rgb(0, 229, 255),
            Color.rgb(160, 120, 255),
            Color.rgb(255, 90, 220),
            Color.rgb(220, 245, 255)
        )
        for (i in 0 until 150) {
            stars.add(
                Star(
                    x = Random.nextFloat() * 2f - 1f,
                    y = Random.nextFloat() * 2f - 1f,
                    z = Random.nextFloat() * 0.95f + 0.05f,
                    color = palette[i % palette.size]
                )
            )
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (style == Style.OFF) return

        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val now = SystemClock.uptimeMillis()
        val dt = ((now - lastFrameMs).coerceIn(1L, 50L)) / 1000f
        lastFrameMs = now
        val t = (now - startMs) / 1000f

        when (style) {
            Style.NEON_SPECTRUM -> drawNeonSpectrum(canvas, w, h, dt, t)
            Style.COSMIC_WARP -> drawCosmicWarp(canvas, w, h, dt, t)
            Style.OFF -> return
        }

        postOnAnimation(frameTick)
    }

    private fun drawNeonSpectrum(canvas: Canvas, w: Float, h: Float, dt: Float, t: Float) {
        // Semi-transparent dark backdrop so it looks vivid over audio tracks OR subtle over video
        canvas.drawColor(Color.argb(130, 6, 10, 20))

        val baseY = h * 0.74f
        val maxBarH = h * 0.44f
        val marginX = w * 0.05f
        val usableW = w - marginX * 2f
        val slotW = usableW / bandCount
        val barW = slotW * 0.68f
        val corner = barW * 0.35f

        if (lastGradH != maxBarH || barShader == null) {
            lastGradH = maxBarH
            barShader = LinearGradient(
                0f, baseY - maxBarH, 0f, baseY,
                intArrayOf(
                    Color.rgb(255, 64, 180),
                    Color.rgb(124, 77, 255),
                    Color.rgb(0, 212, 255)
                ),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        barPaint.shader = barShader

        val beat = if (isPlaying) {
            0.55f + 0.45f * sin(t * 5.2f) * sin(t * 2.1f)
        } else {
            0.12f
        }

        // Dual flowing neon wave ribbons behind bars
        wavePaint.strokeWidth = 3.5f * resources.displayMetrics.density
        for (layer in 0..1) {
            wavePath.reset()
            val amp = (if (isPlaying) h * 0.075f else h * 0.018f) * (if (layer == 0) 1f else 0.7f)
            val freq = if (layer == 0) 0.012f else 0.019f
            val speed = if (layer == 0) 3.4f else -2.6f
            wavePaint.color = if (layer == 0) Color.argb(150, 0, 229, 255) else Color.argb(130, 170, 80, 255)
            val steps = 48
            for (s in 0..steps) {
                val x = (s.toFloat() / steps) * w
                val env = sin((s.toFloat() / steps) * Math.PI).toFloat()
                val y = baseY - maxBarH * 0.35f + sin(x * freq + t * speed) * amp * env
                if (s == 0) wavePath.moveTo(x, y) else wavePath.lineTo(x, y)
            }
            canvas.drawPath(wavePath, wavePaint)
        }

        // Update & draw 40 spectrum bars + reflection
        for (i in 0 until bandCount) {
            val normPos = i.toFloat() / (bandCount - 1).toFloat()
            val arch = sin(normPos * Math.PI).toFloat().coerceAtLeast(0.2f)
            val target = if (isPlaying) {
                val osc = 0.5f + 0.5f * sin(t * bandFreqs[i] + bandPhases[i])
                val sub = 0.5f + 0.5f * cos(t * (bandFreqs[i] * 0.6f) + i * 0.4f)
                (arch * (0.22f + 0.78f * osc * sub) * (0.65f + 0.35f * beat)).coerceIn(0.06f, 1.0f)
            } else {
                0.04f + 0.03f * sin(t * 1.4f + i * 0.3f)
            }

            bandLevels[i] += (target - bandLevels[i]) * (dt * 12f).coerceAtMost(1f)
            if (bandLevels[i] > bandPeaks[i]) {
                bandPeaks[i] = bandLevels[i]
            } else {
                bandPeaks[i] = (bandPeaks[i] - dt * 0.45f).coerceAtLeast(bandLevels[i])
            }

            val left = marginX + i * slotW + (slotW - barW) * 0.5f
            val barH = bandLevels[i] * maxBarH

            // Main bar
            barPaint.alpha = 235
            barRect.set(left, baseY - barH, left + barW, baseY)
            canvas.drawRoundRect(barRect, corner, corner, barPaint)

            // Peak cap
            val peakY = baseY - bandPeaks[i] * maxBarH - 5f
            barRect.set(left, peakY - 4f, left + barW, peakY)
            canvas.drawRoundRect(barRect, 2f, 2f, peakPaint)

            // Mirror reflection underneath
            barPaint.alpha = 65
            val reflH = barH * 0.32f
            barRect.set(left, baseY + 4f, left + barW, baseY + 4f + reflH)
            canvas.drawRoundRect(barRect, corner, corner, barPaint)
        }
    }

    private fun drawCosmicWarp(canvas: Canvas, w: Float, h: Float, dt: Float, t: Float) {
        canvas.drawColor(Color.argb(165, 4, 6, 16))
        if (stars.isEmpty()) initStars()

        val cx = w * 0.5f
        val cy = h * 0.5f
        val scale = min(w, h) * 0.68f
        val warpSpeed = if (isPlaying) 0.55f else 0.12f

        for (st in stars) {
            val prevZ = st.z
            st.z -= warpSpeed * dt
            if (st.z <= 0.03f) {
                st.x = Random.nextFloat() * 2f - 1f
                st.y = Random.nextFloat() * 2f - 1f
                st.z = 1.0f
                continue
            }
            val sx = cx + (st.x / st.z) * scale
            val sy = cy + (st.y / st.z) * scale
            val px = cx + (st.x / prevZ) * scale
            val py = cy + (st.y / prevZ) * scale

            val brightness = ((1f - st.z) * 255f).toInt().coerceIn(40, 255)
            starPaint.color = st.color
            starPaint.alpha = brightness
            starPaint.strokeWidth = ((1f - st.z) * 4.5f + 1.2f)
            canvas.drawLine(px, py, sx, sy, starPaint)
        }

        // Pulsing neon plasma ring in the center
        val baseRadius = min(w, h) * 0.19f
        val pulse = if (isPlaying) 1f + 0.08f * sin(t * 6.0f) else 1f + 0.02f * sin(t * 1.5f)
        val segments = 64
        for (ring in 0..1) {
            wavePath.reset()
            ringPaint.strokeWidth = (if (ring == 0) 4.5f else 2.2f) * resources.displayMetrics.density
            ringPaint.color = if (ring == 0) Color.argb(210, 0, 229, 255) else Color.argb(175, 255, 64, 190)
            val radMult = if (ring == 0) 1.0f else 1.22f
            for (s in 0..segments) {
                val angle = (s.toFloat() / segments) * (Math.PI * 2.0)
                val wobble = if (isPlaying) {
                    sin(angle * (if (ring == 0) 6.0 else 9.0) + t * (if (ring == 0) 4.5 else -3.8)).toFloat() * baseRadius * 0.14f
                } else {
                    sin(angle * 4.0 + t * 1.2).toFloat() * baseRadius * 0.03f
                }
                val r = baseRadius * pulse * radMult + wobble
                val x = cx + cos(angle).toFloat() * r
                val y = cy + sin(angle).toFloat() * r
                if (s == 0) wavePath.moveTo(x, y) else wavePath.lineTo(x, y)
            }
            wavePath.close()
            canvas.drawPath(wavePath, ringPaint)
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(frameTick)
    }
}
