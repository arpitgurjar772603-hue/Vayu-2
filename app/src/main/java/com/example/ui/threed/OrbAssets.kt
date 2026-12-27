package com.example.ui.threed

import android.content.Context
import android.graphics.BitmapFactory
import androidx.annotation.DrawableRes
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.example.R
import com.example.core.OrbStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

enum class OrbMotionKind {
    /** Face-on circular/spiral objects: continuous smooth Z rotation + gentle 3D gyro wobble */
    SPIN_FACE_ON,
    /** Tilted planets, black holes, galaxies, quasars: floating 3D gimbal tilt + orbital sway */
    GIMBAL_FLOAT
}

enum class OrbCategory(val label: String) {
    ALL("All"),
    GIFS("Live GIFs"),
    PLANETS("Planets"),
    BLACK_HOLES("Black Holes"),
    GALAXIES("Galaxies"),
    STARS("Suns & Pulsars"),
    CLASSIC("Classic FX")
}

data class OrbAssetSpec(
    @DrawableRes val drawableRes: Int? = null,
    val gifAssetDir: String? = null,
    val gifFrameCount: Int = 0,
    val gifFrameDurationMs: Long = 55L,
    @DrawableRes val fallbackDrawableRes: Int? = null,
    val motionKind: OrbMotionKind = OrbMotionKind.GIMBAL_FLOAT,
    val category: OrbCategory = OrbCategory.CLASSIC,
    val scaleMultiplier: Float = 1.0f,
    val ambientColorHex: Long = 0xFF00E5FF
)

/**
 * Single source of truth linking every user-uploaded photo & GIF asset (with black background
 * cleanly removed into transparent WebP) to its matching OrbStyle preset.
 */
object OrbAssetCatalog {

    private val gifCache = ConcurrentHashMap<String, List<ImageBitmap>>()

    fun specFor(style: OrbStyle): OrbAssetSpec = when (style) {
        OrbStyle.BLACK_HOLE_GIF -> OrbAssetSpec(
            gifAssetDir = "orbs/blackhole_gif",
            gifFrameCount = 24,
            gifFrameDurationMs = 50L,
            fallbackDrawableRes = R.drawable.orb_black_hole,
            motionKind = OrbMotionKind.GIMBAL_FLOAT,
            category = OrbCategory.GIFS,
            scaleMultiplier = 1.24f,
            ambientColorHex = 0xFFFF6A1A
        )
        OrbStyle.PULSAR_GIF -> OrbAssetSpec(
            gifAssetDir = "orbs/pulsar_gif",
            gifFrameCount = 23,
            gifFrameDurationMs = 55L,
            fallbackDrawableRes = R.drawable.orb_pulsar,
            motionKind = OrbMotionKind.GIMBAL_FLOAT,
            category = OrbCategory.GIFS,
            scaleMultiplier = 1.24f,
            ambientColorHex = 0xFF38BDF8
        )
        OrbStyle.SATURN -> OrbAssetSpec(
            drawableRes = R.drawable.orb_saturn,
            motionKind = OrbMotionKind.GIMBAL_FLOAT,
            category = OrbCategory.PLANETS,
            scaleMultiplier = 1.10f,
            ambientColorHex = 0xFFE5C88B
        )
        OrbStyle.SATURN_POLAR -> OrbAssetSpec(
            drawableRes = R.drawable.orb_saturn_polar,
            motionKind = OrbMotionKind.SPIN_FACE_ON,
            category = OrbCategory.PLANETS,
            scaleMultiplier = 1.06f,
            ambientColorHex = 0xFFC7A47B
        )
        OrbStyle.SATURN_POLAR_GOLD -> OrbAssetSpec(
            drawableRes = R.drawable.orb_saturn_polar_gold,
            motionKind = OrbMotionKind.SPIN_FACE_ON,
            category = OrbCategory.PLANETS,
            scaleMultiplier = 1.06f,
            ambientColorHex = 0xFFEAD4A3
        )
        OrbStyle.JUPITER -> OrbAssetSpec(
            drawableRes = R.drawable.orb_jupiter,
            motionKind = OrbMotionKind.GIMBAL_FLOAT,
            category = OrbCategory.PLANETS,
            scaleMultiplier = 1.04f,
            ambientColorHex = 0xFFC98A5C
        )
        OrbStyle.JUPITER_JUNO -> OrbAssetSpec(
            drawableRes = R.drawable.orb_jupiter_juno,
            motionKind = OrbMotionKind.GIMBAL_FLOAT,
            category = OrbCategory.PLANETS,
            scaleMultiplier = 1.06f,
            ambientColorHex = 0xFF22D3EE
        )
        OrbStyle.SUN -> OrbAssetSpec(
            drawableRes = R.drawable.orb_sun,
            motionKind = OrbMotionKind.SPIN_FACE_ON,
            category = OrbCategory.STARS,
            scaleMultiplier = 1.08f,
            ambientColorHex = 0xFFFFB833
        )
        OrbStyle.SUN_FLARE -> OrbAssetSpec(
            drawableRes = R.drawable.orb_sun_flare,
            motionKind = OrbMotionKind.SPIN_FACE_ON,
            category = OrbCategory.STARS,
            scaleMultiplier = 1.12f,
            ambientColorHex = 0xFFFF7A00
        )
        OrbStyle.BLACK_HOLE -> OrbAssetSpec(
            drawableRes = R.drawable.orb_black_hole,
            motionKind = OrbMotionKind.GIMBAL_FLOAT,
            category = OrbCategory.BLACK_HOLES,
            scaleMultiplier = 1.22f,
            ambientColorHex = 0xFFFFB04F
        )
        OrbStyle.BLACK_HOLE_BLUE -> OrbAssetSpec(
            drawableRes = R.drawable.orb_black_hole_blue,
            motionKind = OrbMotionKind.GIMBAL_FLOAT,
            category = OrbCategory.BLACK_HOLES,
            scaleMultiplier = 1.20f,
            ambientColorHex = 0xFF38BDF8
        )
        OrbStyle.BLACK_HOLE_BLUE_TILT -> OrbAssetSpec(
            drawableRes = R.drawable.orb_black_hole_blue_tilt,
            motionKind = OrbMotionKind.GIMBAL_FLOAT,
            category = OrbCategory.BLACK_HOLES,
            scaleMultiplier = 1.24f,
            ambientColorHex = 0xFF2563EB
        )
        OrbStyle.WORMHOLE -> OrbAssetSpec(
            drawableRes = R.drawable.orb_wormhole,
            motionKind = OrbMotionKind.SPIN_FACE_ON,
            category = OrbCategory.BLACK_HOLES,
            scaleMultiplier = 1.14f,
            ambientColorHex = 0xFFFFB74D
        )
        OrbStyle.MILKY_WAY -> OrbAssetSpec(
            drawableRes = R.drawable.orb_milky_way,
            motionKind = OrbMotionKind.SPIN_FACE_ON,
            category = OrbCategory.GALAXIES,
            scaleMultiplier = 1.14f,
            ambientColorHex = 0xFF93C5FD
        )
        OrbStyle.ANDROMEDA -> OrbAssetSpec(
            drawableRes = R.drawable.orb_andromeda,
            motionKind = OrbMotionKind.GIMBAL_FLOAT,
            category = OrbCategory.GALAXIES,
            scaleMultiplier = 1.18f,
            ambientColorHex = 0xFF60A5FA
        )
        OrbStyle.ANDROMEDA_DEEP -> OrbAssetSpec(
            drawableRes = R.drawable.orb_andromeda_deep,
            motionKind = OrbMotionKind.GIMBAL_FLOAT,
            category = OrbCategory.GALAXIES,
            scaleMultiplier = 1.18f,
            ambientColorHex = 0xFF818CF8
        )
        OrbStyle.ANDROMEDA_PINK -> OrbAssetSpec(
            drawableRes = R.drawable.orb_andromeda_pink,
            motionKind = OrbMotionKind.GIMBAL_FLOAT,
            category = OrbCategory.GALAXIES,
            scaleMultiplier = 1.22f,
            ambientColorHex = 0xFFF472B6
        )
        OrbStyle.QUASAR -> OrbAssetSpec(
            drawableRes = R.drawable.orb_quasar,
            motionKind = OrbMotionKind.SPIN_FACE_ON,
            category = OrbCategory.STARS,
            scaleMultiplier = 1.16f,
            ambientColorHex = 0xFF38BDF8
        )
        OrbStyle.QUASAR_RED -> OrbAssetSpec(
            drawableRes = R.drawable.orb_quasar_red,
            motionKind = OrbMotionKind.GIMBAL_FLOAT,
            category = OrbCategory.STARS,
            scaleMultiplier = 1.14f,
            ambientColorHex = 0xFFFF6D00
        )
        OrbStyle.STAR_PULSAR -> OrbAssetSpec(
            drawableRes = R.drawable.orb_pulsar,
            motionKind = OrbMotionKind.SPIN_FACE_ON,
            category = OrbCategory.STARS,
            scaleMultiplier = 1.14f,
            ambientColorHex = 0xFF38BDF8
        )
        else -> OrbAssetSpec(
            motionKind = OrbMotionKind.GIMBAL_FLOAT,
            category = OrbCategory.CLASSIC,
            scaleMultiplier = 1.0f,
            ambientColorHex = 0xFF00E5FF
        )
    }

    fun stylesInCategory(category: OrbCategory): List<OrbStyle> =
        if (category == OrbCategory.ALL) OrbStyle.entries
        else OrbStyle.entries.filter { specFor(it).category == category }

    fun getCachedGifFrames(dir: String): List<ImageBitmap>? = gifCache[dir]

    suspend fun loadGifFrames(context: Context, dir: String, count: Int): List<ImageBitmap> {
        gifCache[dir]?.let { return it }
        return withContext(Dispatchers.IO) {
            val frames = mutableListOf<ImageBitmap>()
            val am = context.assets
            for (i in 0 until count) {
                val path = "$dir/f_${i.toString().padStart(2, '0')}.webp"
                val bmp = runCatching {
                    am.open(path).use { BitmapFactory.decodeStream(it) }
                }.getOrNull()
                if (bmp != null) frames.add(bmp.asImageBitmap())
            }
            if (frames.isNotEmpty()) {
                gifCache[dir] = frames
            }
            frames
        }
    }
}
