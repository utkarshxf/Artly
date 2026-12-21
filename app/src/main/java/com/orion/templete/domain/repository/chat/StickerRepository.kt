package com.orion.templete.domain.repository.chat

import android.net.Uri
import com.orion.templete.data.model.chat.Sticker
import kotlinx.coroutines.flow.Flow

// What an import did. full = the collection reached its limit and the rest was left out.
data class StickerImportResult(
    val added: Int,
    val duplicates: Int,
    val failed: Int,
    val full: Boolean = false,
)

// A sticker file found in a folder the user opened (WhatsApp's sticker folder), not imported yet
data class StickerCandidate(
    val uri: Uri,
    val name: String,
    val modifiedAt: Long,
)

/**
 * The user's own sticker collection. Stickers are kept on the phone first, so adding and showing them never waits
 * for the network, and are copied to the account in the background (users/{username}/stickers, images in Storage
 * under stickers/{username}/), which makes the collection the same on every phone. Failures carry a user-facing
 * message.
 */
interface StickerRepository {
    // The collection, most recently used first; live
    fun observeStickers(): Flow<List<Sticker>>

    /**
     * Adds picked files: pictures (WebP, PNG, JPEG, GIF) and ".wastickers" packs exported by sticker-maker apps.
     * They are in the collection as soon as this returns (also offline); their upload follows on its own.
     * A picture that is already in the collection is skipped. [onProgress] gets the number of stickers handled.
     */
    suspend fun importFiles(uris: List<Uri>, onProgress: (done: Int) -> Unit = {}): StickerImportResult

    // A sticker someone sent: copies the picture into my own collection, so it stays if they remove theirs
    suspend fun addFromUrl(url: String): Sticker

    // Takes it out of the collection. Stickers already sent stay visible in their chats.
    suspend fun remove(sticker: Sticker)

    // Moves it to the front of the collection; called when it is sent. Never throws.
    suspend fun markUsed(sticker: Sticker)

    /**
     * The URL a sticker is sent with. A sticker that is not uploaded yet is uploaded now, ahead of the ones still
     * waiting their turn; fails (with a user-facing message) when that isn't possible, e.g. offline.
     */
    suspend fun urlFor(sticker: Sticker): String

    /**
     * Where the folder picker should open to find WhatsApp's stickers (it keeps every sticker the user has sent
     * or received as a .webp file), or null when no such hint can be given on this Android version.
     */
    fun whatsAppFolderHint(): Uri?

    // The folder the user granted before (the grant survives restarts), or null
    fun rememberedFolder(): Uri?

    // Keeps the read grant of a folder the user just picked
    fun rememberFolder(tree: Uri)

    // Sticker files in that folder (and its sticker sub-folders), newest first
    suspend fun listFolder(tree: Uri): List<StickerCandidate>
}
