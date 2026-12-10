package com.orion.templete

import android.graphics.*
import androidx.test.core.app.ApplicationProvider
import com.orion.templete.util.WallpaperSetter
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

/** Temporary diagnostic. It records evidence only and never changes app code. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WallpaperPixelDiagnosticTest {
    private fun hex(p: Int) = "#%08X".format(p)
    private fun pts(tag: String, b: Bitmap, xs: IntArray, y: Int) =
        println("DIAG $tag size=${b.width}x${b.height} config=${b.config} alpha=${b.hasAlpha()} pm=${b.isPremultiplied} " + xs.joinToString { "x$it=${hex(b.getPixel(it.coerceIn(0, b.width - 1), y.coerceIn(0, b.height - 1)))}" })

    @Test fun diagnose() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val dir = ctx.cacheDir
        val w = 1600; val h = 1200
        val src = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(src); c.drawColor(Color.GREEN)
        val paint = Paint(); paint.color = Color.RED; c.drawRect(0f, 0f, 100f, h.toFloat(), paint)
        paint.color = Color.BLUE; c.drawRect(1500f, 0f, w.toFloat(), h.toFloat(), paint)
        pts("fixture-memory", src, intArrayOf(50, 800, 1550), 600)
        val png = File(dir, "diag.png"); FileOutputStream(png).use { src.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("DIAG png bytes=${png.length()} sig=" + png.readBytes().take(8).joinToString("") { "%02X".format(it) })
        val dec = BitmapFactory.decodeFile(png.absolutePath)
        if (dec == null) println("DIAG decodeFile=null") else pts("decodeFile", dec, intArrayOf(50, 800, 1550), 600)
        val m = ctx.resources.displayMetrics
        val crop = WallpaperSetter.centreCropRect(w, h, m.widthPixels, m.heightPixels)
        val sample = WallpaperSetter.sampleSizeFor(crop.width(), crop.height(), m.widthPixels, m.heightPixels)
        println("DIAG screen=${m.widthPixels}x${m.heightPixels} crop=$crop sample=$sample")
        try {
            val d = android.graphics.BitmapRegionDecoder.newInstance(png.absolutePath, false)
            val o = BitmapFactory.Options().apply { inSampleSize = sample }
            val r = d?.decodeRegion(crop, o)
            if (r == null) println("DIAG region=null") else pts("region", r, intArrayOf(0, r.width / 2, r.width - 1), r.height / 2)
        } catch (t: Throwable) { println("DIAG region threw $t") }
        val out = WallpaperSetter.decodeForScreen(png, w, h, m.widthPixels, m.heightPixels)
        pts("decodeForScreen-png", out, intArrayOf(0, out.width / 2, out.width - 1), out.height / 2)
        val gif = File(dir, "diag.gif")
        javaClass.classLoader!!.getResourceAsStream("striped.gif")!!.use { i -> gif.outputStream().use { i.copyTo(it) } }
        val g = BitmapFactory.decodeFile(gif.absolutePath)
        if (g == null) println("DIAG gif decode=null") else pts("gif-decode", g, intArrayOf(50, 800, 1550), 600)
        try { println("DIAG gif region decoder=" + (BitmapRegionDecoder.newInstance(gif.absolutePath, false) != null)) } catch (t: Throwable) { println("DIAG gif region threw $t") }
        val go = WallpaperSetter.decodeForScreen(gif, w, h, m.widthPixels, m.heightPixels)
        pts("decodeForScreen-gif", go, intArrayOf(0, go.width / 2, go.width - 1), go.height / 2)
    }
}
