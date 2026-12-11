package com.orion.templete.util

import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

/**
 * Sets a downloaded artwork file as the device wallpaper, home and lock screen.
 *
 * Used only for works the backend marks as wallpaper-eligible
 * (`can_set_wallpaper = true`, public-domain / CC0 only, decided server-side).
 *
 * The source is never decoded at full size: museum originals can be
 * 6,000-12,000 px, and passing a huge bitmap to the wallpaper service can put
 * SystemUI into a crash loop on some devices. We read the bounds, work out the
 * centre crop the screen needs, decode only that region with a sample size
 * that keeps it at least the screen size, then scale to exactly the screen.
 */
object WallpaperSetter {

    suspend fun setFromFile(ctx: Context, src: File): Unit = withContext(Dispatchers.IO) {
        val appCtx = ctx.applicationContext
        val wm = WallpaperManager.getInstance(appCtx)
        if (!wm.isWallpaperSupported) error("This device does not support setting wallpapers")
        if (!wm.isSetWallpaperAllowed) error("Setting wallpapers is not allowed on this device")

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(src.absolutePath, bounds)
        val srcW = bounds.outWidth
        val srcH = bounds.outHeight
        if (srcW <= 0 || srcH <= 0) error("Could not decode the downloaded image")

        val metrics = appCtx.resources.displayMetrics
        val targetW = metrics.widthPixels.coerceAtLeast(1)
        val targetH = metrics.heightPixels.coerceAtLeast(1)

        val bitmap = decodeForScreen(src, srcW, srcH, targetW, targetH)
        try {
            // Home and lock screen both get the artwork
            wm.setBitmap(bitmap, null, true, WallpaperManager.FLAG_SYSTEM or WallpaperManager.FLAG_LOCK)
        } finally {
            bitmap.recycle()
        }
    }

    /** Centre crop, in source pixels, with the screen's aspect ratio. */
    internal fun centreCropRect(srcW: Int, srcH: Int, targetW: Int, targetH: Int): Rect {
        if (srcW <= 0 || srcH <= 0) return Rect(0, 0, srcW.coerceAtLeast(1), srcH.coerceAtLeast(1))
        val targetRatio = targetW.toDouble() / targetH.toDouble()
        val srcRatio = srcW.toDouble() / srcH.toDouble()
        return if (srcRatio > targetRatio) {
            val w = (srcH * targetRatio).roundToInt().coerceIn(1, srcW)
            val left = (srcW - w) / 2
            Rect(left, 0, left + w, srcH)
        } else {
            val h = (srcW / targetRatio).roundToInt().coerceIn(1, srcH)
            val top = (srcH - h) / 2
            Rect(0, top, srcW, top + h)
        }
    }

    /** Largest power-of-two sample that keeps the decoded region at least the target size. */
    internal fun sampleSizeFor(w: Int, h: Int, targetW: Int, targetH: Int): Int {
        if (w <= 0 || h <= 0 || targetW <= 0 || targetH <= 0) return 1
        var sample = 1
        while (w / (sample * 2) >= targetW && h / (sample * 2) >= targetH) sample *= 2
        return sample
    }

    /**
     * Decodes [src] to exactly [targetW] x [targetH]: only the centre crop is decoded, at a
     * sample size that keeps it at least the target size, then scaled down.
     */
    /** Decodes one region of an image file. Returns null when the region cannot be decoded. */
    internal fun interface RegionDecode {
        fun decode(src: File, srcW: Int, srcH: Int, crop: Rect, opts: BitmapFactory.Options): Bitmap?
    }

    /** The platform decoder; tests can supply another. */
    internal val PlatformRegionDecode = RegionDecode { src, srcW, srcH, crop, opts ->
        val decoder = try {
            @Suppress("DEPRECATION")
            BitmapRegionDecoder.newInstance(src.absolutePath, false)
        } catch (t: Throwable) {
            null
        }
        if (decoder == null) {
            null
        } else {
            try {
                if (decoder.width == srcW && decoder.height == srcH) decoder.decodeRegion(crop, opts) else null
            } finally {
                decoder.recycle()
            }
        }
    }

    internal fun decodeForScreen(
        src: File,
        srcW: Int,
        srcH: Int,
        targetW: Int,
        targetH: Int,
        regionDecode: RegionDecode = PlatformRegionDecode
    ): Bitmap {
        val crop = centreCropRect(srcW, srcH, targetW, targetH)
        val sample = sampleSizeFor(crop.width(), crop.height(), targetW, targetH)
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }

        val region: Bitmap? = try {
            regionDecode.decode(src, srcW, srcH, crop, opts)
        } catch (t: Throwable) {
            null
        }

        // Decoders that cannot decode a region fall back to a sampled full decode, cropped to the
        // same centre region so a landscape work is not squashed into the screen shape.
        val decoded = region ?: run {
            val fullSample = sampleSizeFor(srcW, srcH, targetW, targetH)
            val full = BitmapFactory.decodeFile(
                src.absolutePath, BitmapFactory.Options().apply { inSampleSize = fullSample }
            ) ?: error("Could not decode the downloaded image")
            val left = (crop.left / fullSample).coerceIn(0, (full.width - 1).coerceAtLeast(0))
            val top = (crop.top / fullSample).coerceIn(0, (full.height - 1).coerceAtLeast(0))
            val width = (crop.width() / fullSample).coerceIn(1, (full.width - left).coerceAtLeast(1))
            val height = (crop.height() / fullSample).coerceIn(1, (full.height - top).coerceAtLeast(1))
            try {
                val cropped = Bitmap.createBitmap(full, left, top, width, height)
                if (cropped !== full) full.recycle()
                cropped
            } catch (t: Throwable) {
                full
            }
        }

        if (decoded.width == targetW && decoded.height == targetH) return decoded
        val scaled = Bitmap.createScaledBitmap(decoded, targetW, targetH, true)
        if (scaled !== decoded) decoded.recycle()
        return scaled
    }
}
