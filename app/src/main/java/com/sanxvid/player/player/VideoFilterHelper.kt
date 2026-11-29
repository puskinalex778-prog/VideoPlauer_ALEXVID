package com.sanxvid.player.player

import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.view.View

data class VideoColorConfig(
    val brightness: Float = 0f,    // -0.4f .. +0.4f (0 = normal)
    val contrast: Float = 1.0f,    // 0.5f .. 2.0f (1 = normal)
    val saturation: Float = 1.0f,  // 0.0f .. 2.0f (1 = normal, 0 = noir B&W)
    val warmth: Float = 0f,        // 0.0f .. 1.0f (night warm blue-light filter)
    val mirrored: Boolean = false
) {
    fun isDefault(): Boolean {
        return brightness == 0f && contrast == 1.0f && saturation == 1.0f && warmth == 0f && !mirrored
    }

    fun hasColorFilter(): Boolean {
        return brightness != 0f || contrast != 1.0f || saturation != 1.0f || warmth != 0f
    }

    companion object {
        val STANDARD = VideoColorConfig()
        val DARK_SCENES_BOOST = VideoColorConfig(brightness = 0.18f, contrast = 1.12f, saturation = 1.08f)
        val CINEMA_VIVID = VideoColorConfig(brightness = 0.02f, contrast = 1.18f, saturation = 1.28f)
        val NIGHT_WARM = VideoColorConfig(brightness = -0.05f, contrast = 0.96f, saturation = 0.92f, warmth = 0.55f)
        val NOIR_BW = VideoColorConfig(brightness = 0.03f, contrast = 1.25f, saturation = 0.0f)
    }
}

object VideoFilterHelper {

    fun buildColorMatrix(config: VideoColorConfig): ColorMatrix {
        val result = ColorMatrix()

        // Saturation
        if (config.saturation != 1.0f) {
            val sat = ColorMatrix()
            sat.setSaturation(config.saturation.coerceIn(0f, 2.5f))
            result.postConcat(sat)
        }

        // Contrast & Brightness
        if (config.contrast != 1.0f || config.brightness != 0f) {
            val c = config.contrast.coerceIn(0.4f, 2.2f)
            val translate = ((-0.5f * c + 0.5f) + config.brightness) * 255f
            val bc = ColorMatrix(
                floatArrayOf(
                    c, 0f, 0f, 0f, translate,
                    0f, c, 0f, 0f, translate,
                    0f, 0f, c, 0f, translate,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            result.postConcat(bc)
        }

        // Warmth / Night eye-care blue light filter
        if (config.warmth > 0.01f) {
            val w = config.warmth.coerceIn(0f, 1f)
            val warm = ColorMatrix(
                floatArrayOf(
                    1f + 0.08f * w, 0f, 0f, 0f, 0f,
                    0f, 1f - 0.06f * w, 0f, 0f, 0f,
                    0f, 0f, 1f - 0.35f * w, 0f, 0f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            result.postConcat(warm)
        }

        return result
    }

    /**
     * Applies GPU-accelerated color filter to video viewport without restarting playback.
     */
    fun applyToView(view: View, config: VideoColorConfig) {
        if (config.hasColorFilter()) {
            val paint = Paint().apply {
                colorFilter = ColorMatrixColorFilter(buildColorMatrix(config))
            }
            view.setLayerType(View.LAYER_TYPE_HARDWARE, paint)
        } else {
            view.setLayerType(View.LAYER_TYPE_NONE, null)
        }
    }
}
