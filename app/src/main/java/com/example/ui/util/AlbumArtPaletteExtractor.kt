package com.example.ui.util

import android.content.Context
import android.graphics.drawable.BitmapDrawable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.palette.graphics.Palette
import coil.ImageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.example.ui.theme.LosslessCyan
import com.example.ui.theme.StudioAmber
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

val DefaultBackdropTop = Color(0xFFF0F3F8)
val DefaultBackdropMid = Color(0xFFE4E9F0)
val DefaultBackdropBottom = Color(0xFFD8E0EB)

data class ExtractedAlbumColors(
    val primaryAccent: Color = StudioAmber,
    val secondaryGlow: Color = LosslessCyan,
    val backdropTop: Color = DefaultBackdropTop,
    val backdropMid: Color = DefaultBackdropMid,
    val backdropBottom: Color = DefaultBackdropBottom
)

class AlbumArtPaletteExtractor(
    private val context: Context,
    private val imageLoader: ImageLoader
) {
    private val cache = mutableMapOf<String, ExtractedAlbumColors>()

    suspend fun extractColors(artUrl: String?): ExtractedAlbumColors {
        if (artUrl.isNullOrBlank()) return ExtractedAlbumColors()
        cache[artUrl]?.let { return it }

        return withContext(Dispatchers.IO) {
            val result = runCatching {
                val request = ImageRequest.Builder(context)
                    .data(artUrl)
                    .allowHardware(false)
                    .size(160)
                    .build()

                val outcome = imageLoader.execute(request)
                if (outcome is SuccessResult) {
                    val bitmap = (outcome.drawable as? BitmapDrawable)?.bitmap
                    if (bitmap != null) {
                        val palette = Palette.from(bitmap).generate()
                        val vibrant = palette.lightVibrantSwatch?.rgb
                            ?: palette.vibrantSwatch?.rgb
                            ?: palette.dominantSwatch?.rgb
                        val secondary = palette.mutedSwatch?.rgb
                            ?: palette.darkVibrantSwatch?.rgb
                            ?: palette.lightMutedSwatch?.rgb

                        val primaryColor = vibrant?.let { ensureLightBackgroundContrast(Color(it)) }
                            ?: StudioAmber
                        val glowColor = secondary?.let { ensureLightBackgroundContrast(Color(it)) }
                            ?: LosslessCyan

                        val topSeed = palette.dominantSwatch?.rgb
                            ?: palette.vibrantSwatch?.rgb
                            ?: palette.darkVibrantSwatch?.rgb
                            ?: palette.mutedSwatch?.rgb
                        val midSeed = palette.darkVibrantSwatch?.rgb
                            ?: palette.vibrantSwatch?.rgb
                            ?: palette.mutedSwatch?.rgb
                            ?: topSeed
                        val bottomSeed = palette.darkMutedSwatch?.rgb
                            ?: palette.darkVibrantSwatch?.rgb
                            ?: palette.mutedSwatch?.rgb
                            ?: topSeed

                        val backdrop = deriveBackdropColors(
                            topSeed = topSeed?.let { Color(it) },
                            midSeed = midSeed?.let { Color(it) },
                            bottomSeed = bottomSeed?.let { Color(it) }
                        )

                        ExtractedAlbumColors(
                            primaryAccent = primaryColor,
                            secondaryGlow = glowColor,
                            backdropTop = backdrop.first,
                            backdropMid = backdrop.second,
                            backdropBottom = backdrop.third
                        )
                    } else {
                        ExtractedAlbumColors()
                    }
                } else {
                    ExtractedAlbumColors()
                }
            }.getOrDefault(ExtractedAlbumColors())

            cache[artUrl] = result
            result
        }
    }

    private fun ensureLightBackgroundContrast(color: Color): Color {
        // Deepen bright swatches so accents read crisply on airy platinum glass
        val lum = color.luminance()
        return if (lum > 0.34f) {
            Color(
                red = (color.red * 0.58f).coerceIn(0f, 1f),
                green = (color.green * 0.58f).coerceIn(0f, 1f),
                blue = (color.blue * 0.58f).coerceIn(0f, 1f),
                alpha = 1f
            )
        } else {
            color
        }
    }

    companion object {
        internal fun deriveBackdropColors(
            topSeed: Color?,
            midSeed: Color?,
            bottomSeed: Color?
        ): Triple<Color, Color, Color> {
            val top = topSeed?.let {
                tuneBackdropTone(
                    source = it,
                    minSat = 0.08f,
                    maxSat = 0.16f,
                    satScale = 0.24f,
                    minVal = 0.93f,
                    maxVal = 0.97f,
                    monoMinVal = 0.93f,
                    monoMaxVal = 0.96f
                )
            } ?: DefaultBackdropTop

            val mid = midSeed?.let {
                tuneBackdropTone(
                    source = it,
                    minSat = 0.10f,
                    maxSat = 0.20f,
                    satScale = 0.28f,
                    minVal = 0.88f,
                    maxVal = 0.92f,
                    monoMinVal = 0.89f,
                    monoMaxVal = 0.92f
                )
            } ?: DefaultBackdropMid

            val bottom = bottomSeed?.let {
                tuneBackdropTone(
                    source = it,
                    minSat = 0.12f,
                    maxSat = 0.24f,
                    satScale = 0.32f,
                    minVal = 0.82f,
                    maxVal = 0.87f,
                    monoMinVal = 0.84f,
                    monoMaxVal = 0.88f
                )
            } ?: DefaultBackdropBottom

            return Triple(top, mid, bottom)
        }

        private fun tuneBackdropTone(
            source: Color,
            minSat: Float,
            maxSat: Float,
            satScale: Float,
            minVal: Float,
            maxVal: Float,
            monoMinVal: Float,
            monoMaxVal: Float
        ): Color {
            val (h, s, v) = rgbToHsv(source.red, source.green, source.blue)
            val isMonochrome = s <= 0.08f
            val targetSat = if (isMonochrome) {
                s.coerceIn(0f, 0.06f)
            } else {
                (s * satScale).coerceIn(minSat, maxSat)
            }
            val targetVal = if (isMonochrome) {
                v.coerceIn(monoMinVal, monoMaxVal)
            } else {
                v.coerceIn(minVal, maxVal)
            }
            return hsvToColor(h, targetSat, targetVal)
        }

        internal fun rgbToHsv(r: Float, g: Float, b: Float): Triple<Float, Float, Float> {
            val maxC = max(r, max(g, b))
            val minC = min(r, min(g, b))
            val delta = maxC - minC

            val h = when {
                delta == 0f -> 0f
                maxC == r -> 60f * (((g - b) / delta) % 6f)
                maxC == g -> 60f * (((b - r) / delta) + 2f)
                else -> 60f * (((r - g) / delta) + 4f)
            }.let { if (it < 0f) it + 360f else it }

            val s = if (maxC == 0f) 0f else delta / maxC
            return Triple(h, s, maxC)
        }

        internal fun hsvToColor(h: Float, s: Float, v: Float): Color {
            val c = v * s
            val x = c * (1f - abs(((h / 60f) % 2f) - 1f))
            val m = v - c
            val (r1, g1, b1) = when {
                h < 60f -> Triple(c, x, 0f)
                h < 120f -> Triple(x, c, 0f)
                h < 180f -> Triple(0f, c, x)
                h < 240f -> Triple(0f, x, c)
                h < 300f -> Triple(x, 0f, c)
                else -> Triple(c, 0f, x)
            }
            return Color(
                red = (r1 + m).coerceIn(0f, 1f),
                green = (g1 + m).coerceIn(0f, 1f),
                blue = (b1 + m).coerceIn(0f, 1f),
                alpha = 1f
            )
        }
    }
}
