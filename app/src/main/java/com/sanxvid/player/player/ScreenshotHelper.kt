package com.sanxvid.player.player

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

object ScreenshotHelper {

    private const val ALBUM_NAME = "SANXVID"

    data class CaptureResult(
        val success: Boolean,
        val fileName: String = "",
        val savedUri: Uri? = null,
        val width: Int = 0,
        val height: Int = 0,
        val croppedRegion: Boolean = false,
        val previewBitmap: Bitmap? = null,
        val error: String? = null
    )

    fun findTextureView(view: View): TextureView? {
        if (view is TextureView) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                val found = findTextureView(view.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }

    /**
     * Captures the video frame directly from VLCVideoLayout's GPU TextureView at full native video
     * resolution (up to 4K) so zoomed screenshots of small faces/text stay razor-sharp even in portrait!
     * When zoomed in (scale > 1.01) and cropToVisibleViewport = true, renders exactly
     * the zoomed & panned area currently visible on screen without any UI controls.
     */
    fun captureVideoBitmap(
        viewportView: View,
        vlcLayout: View,
        scale: Float,
        translationX: Float,
        translationY: Float,
        cropToVisibleViewport: Boolean,
        colorConfig: VideoColorConfig = VideoColorConfig.STANDARD,
        nativeVideoWidth: Int = 0,
        nativeVideoHeight: Int = 0
    ): Pair<Bitmap?, Boolean> {
        val textureView = findTextureView(vlcLayout) ?: return null to false

        // Capture at native video resolution whenever known (clamped safely to 4K max to avoid OOM)
        val rawBitmap = captureBestResolutionBitmap(textureView, nativeVideoWidth, nativeVideoHeight)
            ?: return null to false

        if (!cropToVisibleViewport || scale <= 1.01f) {
            if (colorConfig.isDefault()) {
                return rawBitmap to false
            }
            val filtered = Bitmap.createBitmap(rawBitmap.width, rawBitmap.height, Bitmap.Config.ARGB_8888)
            val c = Canvas(filtered)
            val m = Matrix().apply {
                if (colorConfig.mirrored) {
                    postScale(-1f, 1f, rawBitmap.width * 0.5f, rawBitmap.height * 0.5f)
                }
            }
            val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                if (colorConfig.hasColorFilter()) {
                    colorFilter = ColorMatrixColorFilter(VideoFilterHelper.buildColorMatrix(colorConfig))
                }
            }
            c.drawBitmap(rawBitmap, m, p)
            rawBitmap.recycle()
            return filtered to false
        }

        val viewportW = viewportView.width
        val viewportH = viewportView.height
        val texW = textureView.width.toFloat()
        val texH = textureView.height.toFloat()
        val vlcW = vlcLayout.width.toFloat()
        val vlcH = vlcLayout.height.toFloat()

        if (viewportW <= 0 || viewportH <= 0 || texW <= 0f || texH <= 0f || vlcW <= 0f || vlcH <= 0f) {
            return rawBitmap to false
        }

        // Compute textureView offset inside vlcLayout
        var offsetX = 0f
        var offsetY = 0f
        var cur: View? = textureView
        while (cur != null && cur != vlcLayout) {
            offsetX += cur.left
            offsetY += cur.top
            cur = cur.parent as? View
        }

        // Preserve crisp high-res output (at least 1920px long side if native supports it, capped at 2160px)
        val viewportLong = maxOf(viewportW, viewportH)
        val desiredLong = maxOf(viewportLong, 1920).coerceAtMost(2160)
        val outScale = desiredLong.toFloat() / viewportLong.toFloat()
        val outW = (viewportW * outScale).roundToInt().coerceAtLeast(1)
        val outH = (viewportH * outScale).roundToInt().coerceAtLeast(1)

        val result = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        canvas.drawColor(Color.BLACK)

        val pivotX = vlcW * 0.5f
        val pivotY = vlcH * 0.5f
        val effectiveScaleX = if (colorConfig.mirrored) -scale else scale

        val matrix = Matrix().apply {
            // Map native-res rawBitmap pixels -> textureView view coordinates
            postScale(texW / rawBitmap.width.toFloat(), texH / rawBitmap.height.toFloat())
            // Position textureView inside vlcLayout
            postTranslate(offsetX, offsetY)
            // Apply vlcLayout zoom (+ optional mirror) around its pivot
            postScale(effectiveScaleX, scale, pivotX, pivotY)
            // Apply vlcLayout translation (pan)
            postTranslate(translationX, translationY)
            // Scale into high-res output canvas
            if (outScale != 1f) {
                postScale(outScale, outScale)
            }
        }

        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            if (colorConfig.hasColorFilter()) {
                colorFilter = ColorMatrixColorFilter(VideoFilterHelper.buildColorMatrix(colorConfig))
            }
        }
        canvas.drawBitmap(rawBitmap, matrix, paint)
        rawBitmap.recycle()

        return result to true
    }

    private fun captureBestResolutionBitmap(
        textureView: TextureView,
        nativeW: Int,
        nativeH: Int
    ): Bitmap? {
        if (nativeW > 64 && nativeH > 64) {
            val maxLong = 3840
            val longSide = maxOf(nativeW, nativeH)
            val capScale = if (longSide > maxLong) maxLong.toFloat() / longSide.toFloat() else 1f
            val capW = (nativeW * capScale).roundToInt().coerceAtLeast(64)
            val capH = (nativeH * capScale).roundToInt().coerceAtLeast(64)
            val nativeBmp = runCatching { textureView.getBitmap(capW, capH) }.getOrNull()
            if (nativeBmp != null) return nativeBmp
        }
        return runCatching { textureView.bitmap }.getOrNull()
    }

    /**
     * Saves PNG or JPEG screenshot into device Gallery album "Pictures/SANXVID"
     * and returns both the Gallery Uri and a compact preview Bitmap for instant 1-tap share/open.
     */
    fun saveBitmapToGallery(
        context: Context,
        bitmap: Bitmap,
        isCroppedRegion: Boolean,
        format: String = "PNG"
    ): CaptureResult {
        val isJpeg = format.equals("JPEG", ignoreCase = true) || format.equals("JPG", ignoreCase = true)
        val ext = if (isJpeg) "jpg" else "png"
        val mime = if (isJpeg) "image/jpeg" else "image/png"
        val compressFormat = if (isJpeg) Bitmap.CompressFormat.JPEG else Bitmap.CompressFormat.PNG
        val quality = if (isJpeg) 95 else 100

        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        val suffix = if (isCroppedRegion) "_zoom" else ""
        val fileName = "${ALBUM_NAME}_${timestamp}${suffix}.$ext"
        val outW = bitmap.width
        val outH = bitmap.height

        // Create compact thumbnail for instant floating preview toast before recycling full bitmap
        val previewThumb = runCatching {
            val maxThumb = 240f
            val ratio = (maxThumb / maxOf(outW, outH).coerceAtLeast(1)).coerceAtMost(1f)
            val tw = (outW * ratio).roundToInt().coerceAtLeast(1)
            val th = (outH * ratio).roundToInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(bitmap, tw, th, true)
        }.getOrNull()

        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Images.Media.MIME_TYPE, mime)
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/$ALBUM_NAME")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: return CaptureResult(false, error = "MediaStore insert failed")

                resolver.openOutputStream(uri)?.use { out ->
                    if (!bitmap.compress(compressFormat, quality, out)) {
                        throw IllegalStateException("Image compression failed")
                    }
                } ?: throw IllegalStateException("OutputStream unavailable")

                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                CaptureResult(
                    success = true,
                    fileName = fileName,
                    savedUri = uri,
                    width = outW,
                    height = outH,
                    croppedRegion = isCroppedRegion,
                    previewBitmap = previewThumb
                )
            } else {
                @Suppress("DEPRECATION")
                val picturesDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES)
                val albumDir = File(picturesDir, ALBUM_NAME).apply { mkdirs() }
                val outFile = File(albumDir, fileName)
                FileOutputStream(outFile).use { out ->
                    if (!bitmap.compress(compressFormat, quality, out)) {
                        throw IllegalStateException("Image compression failed")
                    }
                }
                MediaScannerConnection.scanFile(
                    context,
                    arrayOf(outFile.absolutePath),
                    arrayOf(mime),
                    null
                )
                val shareUri = runCatching {
                    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
                }.getOrNull()
                CaptureResult(
                    success = true,
                    fileName = fileName,
                    savedUri = shareUri,
                    width = outW,
                    height = outH,
                    croppedRegion = isCroppedRegion,
                    previewBitmap = previewThumb
                )
            }
        } catch (e: Exception) {
            previewThumb?.recycle()
            CaptureResult(false, error = e.localizedMessage)
        } finally {
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }
}
