package com.orion.templete

import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import com.orion.templete.util.WallpaperSetter
import kotlinx.coroutines.runBlocking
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
        return f
    }

    @Test fun validImageIsAppliedAsWallpaper() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        shadowOf(WallpaperManager.getInstance(ctx)).setIsWallpaperSupported(true)
        WallpaperSetter.setFromFile(ctx, jpeg(400, 800))
        assertTrue(shadowOf(WallpaperManager.getInstance(ctx)).getBitmap(WallpaperManager.FLAG_SYSTEM) != null ||
            shadowOf(WallpaperManager.getInstance(ctx)).isWallpaperSet(WallpaperManager.FLAG_SYSTEM))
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
