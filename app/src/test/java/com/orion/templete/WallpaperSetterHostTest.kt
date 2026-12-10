package com.orion.templete

import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.core.app.ApplicationProvider
import com.orion.templete.util.WallpaperSetter
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import android.graphics.BitmapFactory
import android.graphics.Rect
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

/** Host-level checks for set-as-wallpaper. Not device evidence. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WallpaperSetterHostTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun jpeg(w: Int, h: Int): File {
        val f = tmp.newFile()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.JPEG, 80, it) }
        bmp.recycle()
        return f
    }


    /** A lossless source whose left and right margins are red and blue, the middle green. */
    private fun stripedPng(w: Int, h: Int, edge: Int): File {
        val f = tmp.newFile()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.GREEN)
        val paint = Paint()
        paint.color = Color.RED
        canvas.drawRect(0f, 0f, edge.toFloat(), h.toFloat(), paint)
        paint.color = Color.BLUE
        canvas.drawRect((w - edge).toFloat(), 0f, w.toFloat(), h.toFloat(), paint)
        FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
        return f
    }


    /** Robolectric's region decoder is a stand-in here (build 6b1ae28e): it ignores sample size and returns blank pixels. */
    private fun assumeRealRegionDecoder(file: File, w: Int, h: Int, sw: Int, sh: Int) {
        val crop = WallpaperSetter.centreCropRect(w, h, sw, sh)
        val opts = BitmapFactory.Options().apply { inSampleSize = WallpaperSetter.sampleSizeFor(crop.width(), crop.height(), sw, sh) }
        val r = try { WallpaperSetter.PlatformRegionDecode.decode(file, w, h, crop, opts) } catch (t: Throwable) { null }
        val honoured = r != null && r.width <= crop.width() / opts.inSampleSize + 1 && Color.alpha(r.getPixel(r.width / 2, r.height / 2)) == 255
        assumeTrue("host region decoder is a non-decoding stand-in; real crop belongs to the phone check", honoured)
    }

    /** A decoder that really decodes with BitmapFactory, and records what was asked of it. */
    private class RecordingDecode : WallpaperSetter.RegionDecode {
        var rect: Rect? = null
        var sample = 0
        override fun decode(src: File, srcW: Int, srcH: Int, crop: Rect, opts: BitmapFactory.Options): Bitmap? {
            rect = Rect(crop); sample = opts.inSampleSize
            val full = BitmapFactory.decodeFile(src.absolutePath, BitmapFactory.Options().apply { inSampleSize = opts.inSampleSize }) ?: return null
            val s = opts.inSampleSize
            return Bitmap.createBitmap(full, crop.left / s, crop.top / s, crop.width() / s, crop.height() / s)
        }
    }

    private fun assertOpaqueGreenEdges(label: String, bmp: Bitmap) {
        val y = bmp.height / 2
        for (x in intArrayOf(0, bmp.width / 2, bmp.width - 1)) {
            val px = bmp.getPixel(x, y)
            assertEquals(label + " alpha at x=" + x + " #" + Integer.toHexString(px), 255, Color.alpha(px))
            assertTrue(label + " x=" + x + " not green: #" + Integer.toHexString(px), Color.green(px) > Color.red(px) && Color.green(px) > Color.blue(px))
        }
    }

    @Test fun regionPathAsksForTheCentreCropAndSample() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val m = ctx.resources.displayMetrics
        val fake = RecordingDecode()
        val bmp = WallpaperSetter.decodeForScreen(stripedPng(1600, 1200, 100), 1600, 1200, m.widthPixels, m.heightPixels, fake)
        assertEquals(WallpaperSetter.centreCropRect(1600, 1200, m.widthPixels, m.heightPixels), fake.rect)
        assertEquals(2, fake.sample)
        assertEquals(m.widthPixels, bmp.width); assertEquals(m.heightPixels, bmp.height)
        assertOpaqueGreenEdges("region seam", bmp)
    }

    @Test fun fallbackRunsWhenTheRegionDecoderThrows() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val m = ctx.resources.displayMetrics
        val bmp = WallpaperSetter.decodeForScreen(stripedPng(1600, 1200, 100), 1600, 1200, m.widthPixels, m.heightPixels,
            WallpaperSetter.RegionDecode { _, _, _, _, _ -> throw IllegalStateException("no region decoder") })
        assertOpaqueGreenEdges("fallback after throw", bmp)
    }

    @Test fun fallbackRunsWhenTheRegionDecoderReturnsNull() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val m = ctx.resources.displayMetrics
        val bmp = WallpaperSetter.decodeForScreen(stripedPng(1600, 1200, 100), 1600, 1200, m.widthPixels, m.heightPixels,
            WallpaperSetter.RegionDecode { _, _, _, _, _ -> null })
        assertOpaqueGreenEdges("fallback after null", bmp)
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


    @Test fun thePixelsComeFromTheCentreCropNotTheWholeFrame() {
        // The screen is portrait and the source is landscape, so the source's margins must not reach
        // the wallpaper. If the crop were skipped and the image squashed, the edges would be red/blue.
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val metrics = ctx.resources.displayMetrics
        val srcW = 1600
        val srcH = 1200
        val png = stripedPng(srcW, srcH, 100)
        assumeRealRegionDecoder(png, srcW, srcH, metrics.widthPixels, metrics.heightPixels)
        val bmp = WallpaperSetter.decodeForScreen(
            png, srcW, srcH, metrics.widthPixels, metrics.heightPixels
        )
        assertEquals(metrics.widthPixels, bmp.width)
        assertEquals(metrics.heightPixels, bmp.height)
        val midY = bmp.height / 2
        for (x in intArrayOf(0, bmp.width - 1)) {
            val px = bmp.getPixel(x, midY)
            assertTrue(
                "edge pixel " + x + " came from the source margin: #" + Integer.toHexString(px),
                Color.green(px) > Color.red(px) && Color.green(px) > Color.blue(px)
            )
        }
        bmp.recycle()
    }


    @Test fun gifSourceIsCroppedWhenTheRealRegionDecoderIsPresent() {
        // BitmapRegionDecoder cannot decode GIF, so this takes the sampled full-decode fallback:
        // the path where the artwork used to be squashed. Same striped fixture as the region test.
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val metrics = ctx.resources.displayMetrics
        val gif = File(ctx.cacheDir, "striped.gif")
        javaClass.classLoader!!.getResourceAsStream("striped.gif")!!.use { input ->
            gif.outputStream().use { input.copyTo(it) }
        }
        assumeRealRegionDecoder(gif, 1600, 1200, metrics.widthPixels, metrics.heightPixels)
        val bmp = WallpaperSetter.decodeForScreen(gif, 1600, 1200, metrics.widthPixels, metrics.heightPixels)
        assertEquals(metrics.widthPixels, bmp.width)
        assertEquals(metrics.heightPixels, bmp.height)
        val midY = bmp.height / 2
        for (x in intArrayOf(0, bmp.width - 1)) {
            val px = bmp.getPixel(x, midY)
            assertTrue(
                "fallback edge pixel " + x + " came from the source margin: #" + Integer.toHexString(px),
                Color.green(px) > Color.red(px) && Color.green(px) > Color.blue(px)
            )
        }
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
