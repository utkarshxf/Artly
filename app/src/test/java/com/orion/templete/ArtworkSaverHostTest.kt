package com.orion.templete

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import com.orion.templete.util.ArtworkSaver
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File

/** Host-level checks for save-to-gallery. Not device evidence. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ArtworkSaverHostTest {

    @get:Rule val tmp = TemporaryFolder()

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    @Test fun typeComesFromTheBytesNotTheUrl() {
        val png = bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        assertEquals("png", ArtworkSaver.sniffExtension(png, png.size))
        assertEquals("The_Starry_Night.png", ArtworkSaver.fileNameFor("The Starry Night", ArtworkSaver.sniffExtension(png, png.size)))

        val jpeg = bytes(0xFF, 0xD8, 0xFF, 0xE0)
        assertEquals("jpg", ArtworkSaver.sniffExtension(jpeg, jpeg.size))

        val webp = bytes(0x52, 0x49, 0x46, 0x46, 0, 0, 0, 0, 0x57, 0x45, 0x42, 0x50)
        assertEquals("webp", ArtworkSaver.sniffExtension(webp, webp.size))

        val tiff = bytes(0x49, 0x49, 0x2A, 0x00)
        assertEquals("tif", ArtworkSaver.sniffExtension(tiff, tiff.size))
        assertEquals("etching.tif", ArtworkSaver.fileNameFor("etching", "tif"))

        val unknown = bytes(0x00, 0x01, 0x02, 0x03)
        assertNull(ArtworkSaver.sniffExtension(unknown, unknown.size))
        assertEquals("artwork.jpg", ArtworkSaver.fileNameFor(null, null))
        assertEquals("artwork.jpg", ArtworkSaver.fileNameFor("   ", "bmp"))
    }

    @Test fun aDownloadedPngKeepsItsOwnExtension() {
        val png = tmp.newFile("download.img").apply {
            writeBytes(bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        }
        assertEquals("png", ArtworkSaver.sniffExtension(png))
        assertEquals("Guernica.png", ArtworkSaver.fileNameFor("Guernica", ArtworkSaver.sniffExtension(png)))
    }

    @Test fun saveWritesTheBytesIntoPicturesArtistryOnApi29Plus() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val payload = byteArrayOf(11, 22, 33, 44, 55)
        val src = tmp.newFile("src.img").apply { writeBytes(payload) }

        val resolver = ctx.contentResolver
        val base = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val target = Uri.parse("$base/1")
        val sink = ByteArrayOutputStream()
        shadowOf(resolver).registerOutputStream(target, sink)

        val uri = ArtworkSaver.saveToGallery(ctx, src, "The_Starry_Night.jpg")

        assertEquals(target, uri)
        assertTrue(sink.toByteArray().contentEquals(payload))

        val inserted: ContentValues = shadowOf(resolver).insertStatements[0].contentValues
        assertEquals("The_Starry_Night.jpg", inserted.getAsString(MediaStore.Images.Media.DISPLAY_NAME))
        assertEquals("image/jpeg", inserted.getAsString(MediaStore.Images.Media.MIME_TYPE))
        assertEquals(
            "${Environment.DIRECTORY_PICTURES}/Artistry",
            inserted.getAsString(MediaStore.Images.Media.RELATIVE_PATH)
        )
        assertEquals(1, inserted.getAsInteger(MediaStore.Images.Media.IS_PENDING)?.toInt())

        val cleared = shadowOf(resolver).updateStatements.last().contentValues
        assertEquals(0, cleared.getAsInteger(MediaStore.Images.Media.IS_PENDING)?.toInt())
    }

    @Test @Config(sdk = [28]) fun saveWritesTheFileIntoPicturesArtistryBeforeApi29() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val payload = byteArrayOf(7, 8, 9)
        val src = tmp.newFile("src.img").apply { writeBytes(payload) }

        val uri = ArtworkSaver.saveToGallery(ctx, src, "Sunflowers.png")

        assertEquals("file", uri.scheme)
        val dest = File(uri.path!!)
        assertTrue(dest.exists())
        assertTrue(dest.readBytes().contentEquals(payload))
        assertEquals("Sunflowers.png", dest.name)
        assertEquals("Artistry", dest.parentFile?.name)
    }
}
