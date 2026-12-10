package com.orion.templete

import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import com.orion.templete.util.WallpaperSetter
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream

/** Host-level checks for set-as-wallpaper. Not device evidence. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WallpaperSetterHostTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun jpeg(w: Int, h: Int): File {
        val f = tmp.newFile()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.JPEG, 80, it) }
        bmp.recycle()
        return f
    }

    @Test fun museumSizeSourceIsCroppedAndSampledNotDecodedWhole() {
        // 12000x8000 original on a 1080x2400 screen: 96M source pixels
        val crop = WallpaperSetter.centreCropRect(12000, 8000, 1080, 2400)
        assertEquals(8000, crop.height())
        assertTrue("crop width ${crop.width()} must be below the source width", crop.width() < 12000)
        assertTrue("crop must be centred", crop.left > 0)

        val sample = WallpaperSetter.sampleSizeFor(crop.width(), crop.height(), 1080, 2400)
        assertTrue("a museum-size image must be sampled, got $sample", sample >= 2)
        val decodedPixels = (crop.width() / sample).toLong() * (crop.height() / sample).toLong()
        assertTrue("decoded $decodedPixels px is not far below the 96M source", decodedPixels < 12_000_000L)
    }

    @Test fun portraitSourceIsCroppedToTheScreenAspect() {
        val crop = WallpaperSetter.centreCropRect(4000, 6000, 1080, 2400)
        assertEquals(6000, crop.height())
        assertEquals(2700, crop.width())
        assertEquals((4000 - 2700) / 2, crop.left)
        assertEquals(0, crop.top)
    }

    @Test fun decodedBitmapIsExactlyTheScreenSize() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val metrics = ctx.resources.displayMetrics
        val bmp = WallpaperSetter.decodeForScreen(jpeg(1600, 1200), 1600, 1200, metrics.widthPixels, metrics.heightPixels)
        assertEquals(metrics.widthPixels, bmp.width)
        assertEquals(metrics.heightPixels, bmp.height)
        bmp.recycle()
    }

    @Test fun validImageIsAppliedToHomeAndLock() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val wm = WallpaperManager.getInstance(ctx)
        shadowOf(wm).setIsWallpaperSupported(true)
        WallpaperSetter.setFromFile(ctx, jpeg(400, 800))
        assertNotNull(shadowOf(wm).getBitmap(WallpaperManager.FLAG_SYSTEM))
        assertNotNull(shadowOf(wm).getBitmap(WallpaperManager.FLAG_LOCK))
    }

    @Test fun undecodableFileFailsWithAMessageNotACrash() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        shadowOf(WallpaperManager.getInstance(ctx)).setIsWallpaperSupported(true)
        val bad = tmp.newFile().apply { writeText("not an image") }
        try {
            WallpaperSetter.setFromFile(ctx, bad)
            fail("expected an error")
        } catch (e: IllegalStateException) {
            assertNotNull(e.message)
        }
    }

    @Test fun unsupportedDeviceFailsWithAMessage() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        shadowOf(WallpaperManager.getInstance(ctx)).setIsWallpaperSupported(false)
        try {
            WallpaperSetter.setFromFile(ctx, jpeg(100, 100))
            fail("expected an error")
        } catch (e: IllegalStateException) {
            assertNotNull(e.message)
        }
    }
}
