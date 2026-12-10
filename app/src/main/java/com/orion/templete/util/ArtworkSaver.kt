package com.orion.templete.util

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File

/**
 * Downloads and saves high-resolution artwork to the user's gallery.
 *
 * Used only for works the backend marks as saveable (`can_save = true`,
 * public-domain / CC0 only, decided server-side in RightsPolicy). The client
 * never parses licence strings; a missing flag means no save.
 *
 * Bytes are streamed to a cache file first and copied from there into
 * MediaStore, so the original is never decoded into a Bitmap (museum
 * originals can be 6,000-12,000 px, hundreds of MB decoded). Bytes are
 * copied, never re-encoded, to keep embedded ICC profiles.
 */
object ArtworkSaver {

    private val client = OkHttpClient()

    suspend fun downloadToCache(ctx: Context, url: String): File = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url).build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("Download failed (HTTP ${response.code})")
            val out = File(ctx.cacheDir, "artwork_${System.currentTimeMillis()}.img")
            val body = response.body ?: error("Empty response body")
            body.byteStream().use { input ->
                out.outputStream().use { input.copyTo(it) }
            }
            out
        }
    }

    /**
     * File name from the artwork title and the extension read from the file's own bytes.
     * The type never comes from the URL: a query string or a IIIF-style path would turn a PNG
     * or WebP into a mislabelled JPEG, and a TIFF into an unopenable one.
     */
    fun fileNameFor(title: String?, ext: String?): String {
        val base = (title ?: "artwork")
            .replace(Regex("[^A-Za-z0-9 _-]"), "")
            .trim()
            .replace(' ', '_')
            .ifBlank { "artwork" }
            .take(60)
        val safeExt = ext?.lowercase()?.takeIf { it in KNOWN_EXTENSIONS } ?: "jpg"
        return "$base.$safeExt"
    }

    /** Extension read from the file's leading bytes, or null when the type is not recognised. */
    fun sniffExtension(src: File): String? = try {
        val head = ByteArray(12)
        val read = src.inputStream().use { it.read(head) }
        sniffExtension(head, read)
    } catch (t: Throwable) {
        null
    }

    internal fun sniffExtension(head: ByteArray, read: Int): String? {
        if (read >= 3 && head[0] == 0xFF.toByte() && head[1] == 0xD8.toByte() && head[2] == 0xFF.toByte()) return "jpg"
        if (read >= 4 && head[0] == 0x89.toByte() && head[1] == 0x50.toByte() &&
            head[2] == 0x4E.toByte() && head[3] == 0x47.toByte()
        ) return "png"
        if (read >= 12 && head[0] == 0x52.toByte() && head[1] == 0x49.toByte() &&
            head[2] == 0x46.toByte() && head[3] == 0x46.toByte() &&
            head[8] == 0x57.toByte() && head[9] == 0x45.toByte() &&
            head[10] == 0x42.toByte() && head[11] == 0x50.toByte()
        ) return "webp"
        if (read >= 3 && head[0] == 0x47.toByte() && head[1] == 0x49.toByte() && head[2] == 0x46.toByte()) return "gif"
        if (read >= 4 && ((head[0] == 0x49.toByte() && head[1] == 0x49.toByte() && head[2] == 0x2A.toByte()) ||
                (head[0] == 0x4D.toByte() && head[1] == 0x4D.toByte() && head[2] == 0x00.toByte() && head[3] == 0x2A.toByte()))
        ) return "tif"
        return null
    }

    private fun mimeFor(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "png" -> "image/png"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "tif", "tiff" -> "image/tiff"
        else -> "image/jpeg"
    }

    private val KNOWN_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "tif", "tiff")

    /** [dir]/[name], with _2, _3 ... appended when that name is already taken. */
    internal fun uniqueFile(dir: File, name: String): File {
        val candidate = File(dir, name)
        if (!candidate.exists()) return candidate
        val base = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "")
        var index = 1
        while (true) {
            index++
            val next = File(dir, if (ext.isEmpty()) "${base}_$index" else "${base}_$index.$ext")
            if (!next.exists()) return next
        }
    }

    suspend fun saveToGallery(ctx: Context, src: File, name: String): Uri = withContext(Dispatchers.IO) {
        val appCtx = ctx.applicationContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = appCtx.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, mimeFor(name))
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Artistry")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values
            ) ?: error("MediaStore insert failed")
            try {
                resolver.openOutputStream(uri)!!.use { out -> src.inputStream().use { it.copyTo(out) } }
                resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
                uri
            } catch (t: Throwable) {
                resolver.delete(uri, null, null) // don't leave a stuck pending row
                throw t
            }
        } else {
            // API 24-28: WRITE_EXTERNAL_STORAGE (maxSdkVersion 28), requested at runtime
            @Suppress("DEPRECATION")
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                "Artistry"
            ).apply { mkdirs() }
            // Never overwrite an earlier save: non-Latin titles all clean down to "artwork"
            val dest = uniqueFile(dir, name).also { src.copyTo(it, overwrite = false) }
            MediaScannerConnection.scanFile(appCtx, arrayOf(dest.path), arrayOf(mimeFor(name)), null)
            Uri.fromFile(dest)
        }
    }
}
