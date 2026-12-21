package com.orion.templete.data.chat.stickers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// Sticker files are recognised by their first bytes, never by name or declared type
class StickerFormatTest {

    private fun ascii(text: String): ByteArray = text.toByteArray(Charsets.US_ASCII)

    // "RIFF" <size> "WEBP" <first chunk> <chunk size> <payload>
    private fun webp(chunk: String, vararg payload: Int): ByteArray =
        ascii("RIFF") + byteArrayOf(0x24, 0, 0, 0) + ascii("WEBP") + ascii(chunk) + byteArrayOf(10, 0, 0, 0) +
            ByteArray(payload.size) { payload[it].toByte() } + ByteArray(12)

    @Test
    fun recognisesTheFormatsAStickerCanBeMadeFrom() {
        assertEquals(StickerFormat.WEBP, StickerFormat.detect(webp("VP8 ")))
        assertEquals(StickerFormat.WEBP, StickerFormat.detect(webp("VP8L")))
        assertEquals(StickerFormat.WEBP, StickerFormat.detect(webp("VP8X", 0x10)))
        assertEquals(StickerFormat.GIF, StickerFormat.detect(ascii("GIF89a") + ByteArray(8)))
        assertEquals(StickerFormat.GIF, StickerFormat.detect(ascii("GIF87a") + ByteArray(8)))
        assertEquals(
            StickerFormat.PNG,
            StickerFormat.detect(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0)),
        )
        assertEquals(
            StickerFormat.JPEG,
            StickerFormat.detect(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 0)),
        )
    }

    @Test
    fun anythingElseIsNotASticker() {
        assertNull(StickerFormat.detect(ByteArray(0)))
        assertNull(StickerFormat.detect(ascii("GIF")))
        assertNull(StickerFormat.detect(ascii("hello, this is a text file")))
        // a RIFF file that is not WebP (a .wav), and a WebP header cut short
        assertNull(StickerFormat.detect(ascii("RIFF") + ByteArray(4) + ascii("WAVEfmt ") + ByteArray(8)))
        assertNull(StickerFormat.detect(ascii("RIFF") + ByteArray(4) + ascii("WEB")))
        // a pack is a zip, not a picture
        assertNull(StickerFormat.detect(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0, 0, 0, 0)))
    }

    @Test
    fun onlyExtendedWebpWithTheAnimationFlagMoves() {
        assertTrue(StickerFormat.isAnimated(webp("VP8X", 0x02)))
        // animation together with alpha and other flags
        assertTrue(StickerFormat.isAnimated(webp("VP8X", 0x12)))
        assertTrue(StickerFormat.isAnimated(webp("VP8X", 0x3E)))
        // extended format without it: a still picture with transparency
        assertFalse(StickerFormat.isAnimated(webp("VP8X", 0x10)))
        assertFalse(StickerFormat.isAnimated(webp("VP8X", 0x00)))
        // the simple formats are single pictures, whatever byte sits where the flags would be
        assertFalse(StickerFormat.isAnimated(webp("VP8 ", 0x02)))
        assertFalse(StickerFormat.isAnimated(webp("VP8L", 0x02)))
    }

    @Test
    fun gifsAreKeptAsAnimationsAndOtherPicturesAreStill() {
        assertTrue(StickerFormat.isAnimated(ascii("GIF89a") + ByteArray(8)))
        assertFalse(StickerFormat.isAnimated(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0)))
        assertFalse(StickerFormat.isAnimated(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0, 0)))
        assertFalse(StickerFormat.isAnimated(ByteArray(0)))
        // "RIFF....WEBPVP8X" cut off before the flags byte
        assertFalse(StickerFormat.isAnimated(ascii("RIFF") + ByteArray(4) + ascii("WEBPVP8X")))
    }

    @Test
    fun aPackFileIsAZip() {
        assertTrue(StickerFormat.isZip(byteArrayOf(0x50, 0x4B, 0x03, 0x04)))
        assertTrue(StickerFormat.isZip(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14, 0, 0, 0)))
        assertFalse(StickerFormat.isZip(byteArrayOf(0x50, 0x4B, 0x03)))
        assertFalse(StickerFormat.isZip(webp("VP8 ")))
    }

    @Test
    fun everyFormatHasItsFileNameAndType() {
        assertEquals("webp", StickerFormat.WEBP.extension)
        assertEquals("image/webp", StickerFormat.WEBP.contentType)
        assertEquals("gif", StickerFormat.GIF.extension)
        assertEquals("image/gif", StickerFormat.GIF.contentType)
        assertEquals("png", StickerFormat.PNG.extension)
        assertEquals("jpg", StickerFormat.JPEG.extension)
        assertEquals("image/jpeg", StickerFormat.JPEG.contentType)
    }
}
