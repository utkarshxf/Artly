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

    @Test fun fileNameKeepsReadableTitleAndAllowedExtension() {
        assertEquals("The_Starry_Night.jpg", ArtworkSaver.fileNameFor("The Starry Night", "https://x/y.jpg"))
        assertEquals("Sunflowers.png", ArtworkSaver.fileNameFor("Sun/flowers?", "https://x/y.png"))
        assertEquals("artwork.jpg", ArtworkSaver.fileNameFor(null, "https://x/y"))
        assertEquals("artwork.jpg", ArtworkSaver.fileNameFor("   ", "https://x/y.gif"))
        assertEquals("wide.webp", ArtworkSaver.fileNameFor("wide", "https://x/y.webp"))
    }

    @Test fun saveWritesTheBytesIntoPicturesArtistryOnApi29Plus() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val bytes = byteArrayOf(11, 22, 33, 44, 55)
        val src = tmp.newFile("src.img").apply { writeBytes(bytes) }

        val resolver = ctx.contentResolver
        val base = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val target = Uri.parse("$base/1")
        val sink = ByteArrayOutputStream()
        shadowOf(resolver).registerOutputStream(target, sink)

        val uri = ArtworkSaver.saveToGallery(ctx, src, "The_Starry_Night.jpg")

        assertEquals(target, uri)
        assertTrue(sink.toByteArray().contentEquals(bytes))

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
        val bytes = byteArrayOf(7, 8, 9)
        val src = tmp.newFile("src.img").apply { writeBytes(bytes) }

        val uri = ArtworkSaver.saveToGallery(ctx, src, "Sunflowers.png")

        assertEquals("file", uri.scheme)
        val dest = File(uri.path!!)
        assertTrue(dest.exists())
        assertTrue(dest.readBytes().contentEquals(bytes))
        assertEquals("Sunflowers.png", dest.name)
        assertEquals("Artistry", dest.parentFile?.name)
    }
}
