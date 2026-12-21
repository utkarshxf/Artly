package com.orion.templete.data.chat.stickers

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest
import kotlin.math.max
import kotlin.math.roundToInt

// A picture as it is stored in the collection and sent in chats
class PreparedSticker(
    val id: String, // SHA-256 of `bytes`: the same picture always gets the same id
    val bytes: ByteArray,
    val format: StickerFormat,
    val width: Int,
    val height: Int,
    val animated: Boolean,
)

/*
 * Turns any picked image into a sticker file.
 * - Animated pictures (GIF, animated WebP) are kept byte for byte: re-encoding would lose the animation. They only
 *   have to be small enough.
 * - A still WebP that already is sticker-sized (WhatsApp's are 512 x 512, about 100 KB) is kept as it is too.
 * - Anything else is scaled down to 512 px on its long side and saved as WebP, which keeps transparency.
 * Call it off the main thread.
 */
object StickerCodec {
    const val MAX_SIDE = 512
    const val MAX_ANIMATED_BYTES = 1024 * 1024
    // Bigger than any photo a phone takes; a file beyond this is not read at all
    const val MAX_INPUT_BYTES = 12 * 1024 * 1024
    private const val KEEP_STATIC_BYTES = 300 * 1024
    private const val WEBP_QUALITY = 90

    @Throws(IOException::class)
    fun prepare(bytes: ByteArray): PreparedSticker {
        val format = StickerFormat.detect(bytes) ?: throw IOException("Not an image a sticker can be made from")
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        // bounds-only decoding always returns null; success shows up as outWidth / outHeight
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val width = bounds.outWidth
        val height = bounds.outHeight
        if (width <= 0 || height <= 0) throw IOException("This image can't be read")

        if (StickerFormat.isAnimated(bytes)) {
            if (bytes.size > MAX_ANIMATED_BYTES) throw IOException("This animated sticker is too large")
            return PreparedSticker(sha256(bytes), bytes, format, width, height, animated = true)
        }
        if (format == StickerFormat.WEBP && max(width, height) <= MAX_SIDE && bytes.size <= KEEP_STATIC_BYTES) {
            return PreparedSticker(sha256(bytes), bytes, format, width, height, animated = false)
        }

        var sample = 1
        while (max(width, height) / (sample * 2) >= MAX_SIDE) sample *= 2
        val decoded = decode(bytes, sample)
        val longSide = max(decoded.width, decoded.height)
        val scaled = if (longSide > MAX_SIDE) {
            val factor = MAX_SIDE.toFloat() / longSide
            val target = Bitmap.createScaledBitmap(
                decoded,
                (decoded.width * factor).roundToInt().coerceAtLeast(1),
                (decoded.height * factor).roundToInt().coerceAtLeast(1),
                true,
            )
            if (target !== decoded) decoded.recycle()
            target
        } else {
            decoded
        }
        val out = ByteArrayOutputStream()
        val saved = scaled.compress(webp(), WEBP_QUALITY, out)
        val outWidth = scaled.width
        val outHeight = scaled.height
        scaled.recycle()
        val encoded = out.toByteArray()
        if (!saved || encoded.isEmpty()) throw IOException("Couldn't save the sticker")
        return PreparedSticker(sha256(encoded), encoded, StickerFormat.WEBP, outWidth, outHeight, animated = false)
    }

    private fun decode(bytes: ByteArray, sample: Int): Bitmap {
        var inSample = sample
        repeat(3) {
            val options = BitmapFactory.Options().apply {
                inSampleSize = inSample
                inPreferredConfig = Bitmap.Config.ARGB_8888 // keeps the transparency of cut-out stickers
            }
            try {
                return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                    ?: throw IOException("This image can't be read")
            } catch (e: OutOfMemoryError) {
                inSample *= 2 // a very large picture on a low-memory phone: decode it smaller
            }
        }
        throw IOException("This image is too large")
    }

    // Lossy WebP with an alpha channel. The old constant means the same below Android 11.
    @Suppress("DEPRECATION")
    private fun webp(): Bitmap.CompressFormat =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP

    fun sha256(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val hex = StringBuilder(digest.size * 2)
        for (b in digest) {
            val v = b.toInt() and 0xFF
            hex.append(HEX[v ushr 4]).append(HEX[v and 0x0F])
        }
        return hex.toString()
    }

    private const val HEX = "0123456789abcdef"
}
