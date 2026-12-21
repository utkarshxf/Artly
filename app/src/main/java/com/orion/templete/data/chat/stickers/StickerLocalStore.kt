package com.orion.templete.data.chat.stickers

import android.content.Context
import android.net.Uri
import android.util.Log
import com.google.gson.Gson
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

// One sticker kept on this phone. url == null: the picture is not in the account yet (its upload is still to come).
data class LocalSticker(
    val id: String,
    val extension: String,
    val width: Int,
    val height: Int,
    val animated: Boolean,
    val addedAt: Long,
    val usedAt: Long,
    val url: String? = null,
)

/*
 * The sticker collection as it is on this phone, so adding and showing stickers never waits for the network:
 *   files/stickers/<user>/<id>.<ext>   the pictures
 *   files/stickers/<user>/index.json   what is known about each of them
 * A sticker is here the moment it is added; StickerRepositoryImpl uploads it to the account afterwards and then
 * records its URL here. One folder per account, so two accounts on one phone never see each other's stickers.
 *
 * Every method reads or writes files: call them off the main thread.
 */
@Singleton
class StickerLocalStore @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    // What index.json holds. Gson fills it by reflection, so everything can be missing in an old or damaged file.
    private class Index(val stickers: List<LocalSticker>? = null)

    private val gson = Gson()
    private val users = HashMap<String, MutableStateFlow<List<LocalSticker>>>()

    fun observe(user: String): StateFlow<List<LocalSticker>> = state(user)

    fun all(user: String): List<LocalSticker> = state(user).value

    fun find(user: String, id: String): LocalSticker? = all(user).firstOrNull { it.id == id }

    fun file(user: String, sticker: LocalSticker): File = File(directory(user), "${sticker.id}.${sticker.extension}")

    /**
     * Keeps the picture and lists it. Returns false when it is already there (the same picture has the same id).
     * [url] is set when the account already has this picture.
     */
    @Synchronized
    fun add(user: String, sticker: PreparedSticker, url: String?, now: Long): Boolean {
        val state = state(user)
        if (state.value.any { it.id == sticker.id }) return false
        val entry = LocalSticker(
            id = sticker.id,
            extension = sticker.format.extension,
            width = sticker.width,
            height = sticker.height,
            animated = sticker.animated,
            addedAt = now,
            usedAt = now,
            url = url,
        )
        val target = file(user, entry)
        // Written next to the target and renamed, so a half-written file is never taken for a sticker
        val partial = File(target.parentFile, target.name + ".part")
        partial.writeBytes(sticker.bytes)
        if (!partial.renameTo(target)) {
            target.delete()
            if (!partial.renameTo(target)) {
                partial.delete()
                throw java.io.IOException("Couldn't keep the sticker on this phone")
            }
        }
        save(user, state.value + entry)
        return true
    }

    @Synchronized
    fun setUrl(user: String, id: String, url: String) {
        val state = state(user)
        if (state.value.none { it.id == id && it.url != url }) return
        save(user, state.value.map { if (it.id == id) it.copy(url = url) else it })
    }

    // Moves a sticker to the front of the collection
    @Synchronized
    fun touch(user: String, id: String, now: Long) {
        val state = state(user)
        if (state.value.none { it.id == id }) return
        save(user, state.value.map { if (it.id == id) it.copy(usedAt = now) else it })
    }

    @Synchronized
    fun remove(user: String, id: String) {
        val state = state(user)
        val entry = state.value.firstOrNull { it.id == id } ?: return
        save(user, state.value.filterNot { it.id == id })
        try {
            file(user, entry).delete()
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't delete a sticker file", e)
        }
    }

    @Synchronized
    private fun state(user: String): MutableStateFlow<List<LocalSticker>> =
        users.getOrPut(user) { MutableStateFlow(load(user)) }

    private fun load(user: String): List<LocalSticker> = try {
        val file = File(directory(user), INDEX)
        if (!file.exists()) {
            emptyList()
        } else {
            val index = gson.fromJson(file.readText(), Index::class.java)
            index?.stickers.orEmpty().filter { entry -> isUsable(user, entry) }
        }
    } catch (e: Exception) {
        // A damaged index only costs the local copies: the account still has every uploaded sticker
        Log.w(TAG, "The local sticker list couldn't be read", e)
        emptyList()
    }

    // Reflection can leave "non-null" fields null: only entries that are complete and still have their file count
    private fun isUsable(user: String, entry: LocalSticker?): Boolean {
        if (entry == null) return false
        val id: String? = entry.id
        val extension: String? = entry.extension
        return id != null && extension != null && ID.matches(id) && EXTENSION.matches(extension) &&
            file(user, entry).exists()
    }

    private fun save(user: String, stickers: List<LocalSticker>) {
        val file = File(directory(user), INDEX)
        val partial = File(file.parentFile, "$INDEX.part")
        partial.writeText(gson.toJson(Index(stickers)))
        if (!partial.renameTo(file)) {
            file.delete()
            partial.renameTo(file)
        }
        state(user).value = stickers
    }

    // Usernames can hold characters a file name can't: the folder is the encoded name
    private fun directory(user: String): File =
        File(File(context.filesDir, ROOT), Uri.encode(user)).apply { mkdirs() }

    private companion object {
        const val TAG = "Stickers"
        const val ROOT = "stickers"
        const val INDEX = "index.json"
        val ID = Regex("[0-9a-f]{64}")
        val EXTENSION = Regex("[a-z0-9]{1,5}")
    }
}
