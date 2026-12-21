package com.orion.templete.data.chat.stickers

// What kind of image a file is, read from its first bytes (file names and declared types can't be trusted: a
// WhatsApp sticker is a .webp, a sticker-maker export may be anything). Plain Kotlin, no Android classes.
enum class StickerFormat(val extension: String, val contentType: String) {
    WEBP("webp", "image/webp"),
    GIF("gif", "image/gif"),
    PNG("png", "image/png"),
    JPEG("jpg", "image/jpeg");

    companion object {
        // null = not an image a sticker can be made from
        fun detect(bytes: ByteArray): StickerFormat? = when {
            isWebp(bytes) -> WEBP
            startsWith(bytes, 'G'.code, 'I'.code, 'F'.code, '8'.code) -> GIF
            startsWith(bytes, 0x89, 'P'.code, 'N'.code, 'G'.code, 0x0D, 0x0A, 0x1A, 0x0A) -> PNG
            startsWith(bytes, 0xFF, 0xD8, 0xFF) -> JPEG
            else -> null
        }

        /**
         * Whether the image moves. A GIF is always treated as animated (it is kept as it is either way). A WebP is
         * animated when it uses the extended format (a "VP8X" first chunk) with the animation flag set; the simple
         * lossy ("VP8 ") and lossless ("VP8L") formats are single pictures.
         */
        fun isAnimated(bytes: ByteArray): Boolean = when (detect(bytes)) {
            GIF -> true
            WEBP -> bytes.size > VP8X_FLAGS && ascii(bytes, 12, "VP8X") && (bytes[VP8X_FLAGS].toInt() and ANIMATION_FLAG) != 0
            else -> false
        }

        // A zip archive: a ".wastickers" pack exported by a sticker-maker app is one
        fun isZip(bytes: ByteArray): Boolean = startsWith(bytes, 'P'.code, 'K'.code, 0x03, 0x04)

        // "RIFF" <size> "WEBP"
        private fun isWebp(bytes: ByteArray): Boolean = bytes.size >= 16 && ascii(bytes, 0, "RIFF") && ascii(bytes, 8, "WEBP")

        private fun ascii(bytes: ByteArray, offset: Int, text: String): Boolean {
            if (bytes.size < offset + text.length) return false
            for (i in text.indices) {
                if (bytes[offset + i].toInt() != text[i].code) return false
            }
            return true
        }

        private fun startsWith(bytes: ByteArray, vararg magic: Int): Boolean {
            if (bytes.size < magic.size) return false
            for (i in magic.indices) {
                if ((bytes[i].toInt() and 0xFF) != magic[i]) return false
            }
            return true
        }

        // RIFF header (12) + "VP8X" (4) + chunk size (4) -> the flags byte
        private const val VP8X_FLAGS = 20
        private const val ANIMATION_FLAG = 0x02
    }
}
