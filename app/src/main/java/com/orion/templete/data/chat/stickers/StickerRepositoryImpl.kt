package com.orion.templete.data.chat.stickers

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.util.Log
import com.google.firebase.Timestamp
import com.google.firebase.firestore.CollectionReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.google.firebase.storage.FirebaseStorage
import com.google.firebase.storage.StorageMetadata
import com.orion.templete.data.chat.ChatCoroutineScope
import com.orion.templete.data.chat.ChatErrors
import com.orion.templete.data.chat.ChatUnavailableException
import com.orion.templete.data.model.chat.Sticker
import com.orion.templete.domain.repository.chat.ChatSession
import com.orion.templete.domain.repository.chat.StickerCandidate
import com.orion.templete.domain.repository.chat.StickerImportResult
import com.orion.templete.domain.repository.chat.StickerRepository
import com.orion.templete.util.SecureStorage
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipInputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext
import kotlin.math.max

/*
 * The sticker collection is kept on the phone first (StickerLocalStore: a folder of pictures, like WhatsApp's) and
 * copied to the account in the background:
 *   users/{username}/stickers/{id}   {url, width, height, animated, addedAt, usedAt}; id = SHA-256 of the image
 *   stickers/{username}/{id}.{ext}   the image (Storage)
 *
 * - Adding stickers only writes local files, so it is instant and works offline. Each new sticker is then uploaded,
 *   a few at a time.
 * - A sticker is sent as an image message whose imageUrl is the collection's own file in Storage, so it needs its
 *   URL first. Sending one that has not been uploaded yet uploads it right away, ahead of the ones still waiting.
 * - Stickers added on another phone only exist in the account; they are shown from their URL.
 * - Removing a sticker deletes its local file and its document, not the picture in Storage: chats it was sent in
 *   still show it. The pictures go when the account is deleted.
 */
@Singleton
class StickerRepositoryImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val db: FirebaseFirestore,
    private val storage: FirebaseStorage,
    private val secureStorage: SecureStorage,
    private val chatSession: ChatSession,
    private val local: StickerLocalStore,
    private val appScope: ChatCoroutineScope,
) : StickerRepository {

    // Counts of one import, shared by the pictures and packs in it
    private class Tally {
        var added = 0
        var duplicates = 0
        var failed = 0
        var full = false
        val handled: Int get() = added + duplicates + failed
    }

    // The account's stickers as last seen (user -> id -> sticker): what is already uploaded needs no second upload
    private val remoteSeen = ConcurrentHashMap<String, Map<String, Sticker>>()

    // Background uploads wait here; a sticker that is being sent does not
    private val uploadSlots = Semaphore(PARALLEL_UPLOADS)

    // "<user>/<id>" of stickers that already have a background upload queued or running
    private val queued: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())

    // One upload per sticker at a time, whoever asks for it
    private val uploadLocks = ConcurrentHashMap<String, Mutex>()

    override fun observeStickers(): Flow<List<Sticker>> = flow {
        val me = currentUsername()
        if (me == null) {
            emit(emptyList())
            return@flow
        }
        // What an earlier run could not upload (offline, app closed) goes out now
        resumeUploads(me)
        emitAll(
            combine(local.observe(me), accountStickers(me)) { mine, theirs -> merge(me, mine, theirs) }
        )
    }.flowOn(Dispatchers.IO)

    // The account's side of the collection. It starts empty so the local stickers show without waiting for the
    // sign-in or the network, and a failing listener just leaves it at what the phone has.
    private fun accountStickers(me: String): Flow<List<Sticker>> = callbackFlow {
        try {
            chatSession.ensureSignedIn()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Chat session not ready for stickers: ${e.message}")
        }
        val registration = stickers(me)
            .orderBy(F_USED_AT, Query.Direction.DESCENDING)
            .limit(MAX_STICKERS.toLong())
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.w(TAG, "The account's stickers couldn't be read: ${error.message}")
                    return@addSnapshotListener
                }
                if (snapshot != null) {
                    val list = snapshot.documents.mapNotNull { it.toSticker() }
                    remoteSeen[me] = list.associateBy { it.id }
                    trySend(list)
                }
            }
        awaitClose { registration.remove() }
    }.onStart { emit(remoteSeen[me]?.values?.toList().orEmpty()) }

    // One list from both sides, most recently used first
    private fun merge(me: String, mine: List<LocalSticker>, theirs: List<Sticker>): List<Sticker> {
        val account = theirs.associateBy { it.id }
        val merged = ArrayList<Sticker>(mine.size + theirs.size)
        val onPhone = HashSet<String>(mine.size * 2)
        for (entry in mine) {
            onPhone += entry.id
            val uploaded = account[entry.id]
            val url = entry.url ?: uploaded?.url
            // The account has it (added from another phone too, or the URL was never recorded here): remember it
            if (entry.url == null && url != null) local.setUrl(me, entry.id, url)
            merged += Sticker(
                id = entry.id,
                url = url.orEmpty(),
                width = entry.width,
                height = entry.height,
                animated = entry.animated,
                addedAt = entry.addedAt,
                usedAt = max(entry.usedAt, uploaded?.usedAt ?: 0L),
                localPath = local.file(me, entry).path,
                pending = url == null,
            )
        }
        for (sticker in theirs) {
            if (sticker.id !in onPhone) merged += sticker
        }
        merged.sortByDescending { it.usedAt }
        return merged
    }

    // ------------------------------------------------------------------------------------------------ adding

    override suspend fun importFiles(uris: List<Uri>, onProgress: (done: Int) -> Unit): StickerImportResult {
        val me = requireMe()
        val tally = Tally()
        withContext(Dispatchers.IO) {
            for (uri in uris) {
                coroutineContext.ensureActive()
                if (tally.full) break
                try {
                    importFile(me, uri, tally, onProgress)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Couldn't import a sticker file", e)
                    tally.failed++
                }
                onProgress(tally.handled)
            }
        }
        return StickerImportResult(tally.added, tally.duplicates, tally.failed, tally.full)
    }

    // One picked file: a picture, or a ".wastickers" pack (a zip of .webp stickers plus a tray icon and two texts)
    private suspend fun importFile(me: String, uri: Uri, tally: Tally, onProgress: (Int) -> Unit) {
        val input = try {
            context.contentResolver.openInputStream(uri)
        } catch (e: SecurityException) {
            throw IOException("This file can't be opened any more", e)
        } ?: throw IOException("This file can't be opened")
        BufferedInputStream(input).use { stream ->
            stream.mark(HEAD_BYTES)
            val head = ByteArray(HEAD_BYTES)
            val read = readInto(stream, head)
            stream.reset()
            if (read == HEAD_BYTES && StickerFormat.isZip(head)) {
                importPack(me, stream, tally, onProgress)
            } else {
                val bytes = readCapped(stream, StickerCodec.MAX_INPUT_BYTES) ?: throw IOException("This file is too large")
                keep(me, StickerCodec.prepare(bytes), tally)
            }
        }
    }

    private suspend fun importPack(me: String, stream: InputStream, tally: Tally, onProgress: (Int) -> Unit) {
        ZipInputStream(stream).use { zip ->
            var entries = 0
            while (!tally.full) {
                coroutineContext.ensureActive()
                val entry = zip.nextEntry ?: break
                if (++entries > MAX_PACK_ENTRIES) break
                // The stickers of a pack are its .webp files; the tray icon (.png) and the texts are not stickers
                if (entry.isDirectory || !entry.name.endsWith(".webp", ignoreCase = true)) continue
                val bytes = readCapped(zip, StickerCodec.MAX_ANIMATED_BYTES)
                if (bytes == null) {
                    // Not a sticker pack entry any more. Stop here: skipping it would mean unpacking all of it.
                    tally.failed++
                    break
                }
                try {
                    keep(me, StickerCodec.prepare(bytes), tally)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Couldn't import a sticker of a pack", e)
                    tally.failed++
                }
                onProgress(tally.handled)
            }
        }
    }

    // Puts one prepared picture into the collection on the phone; its upload follows in the background
    private fun keep(me: String, sticker: PreparedSticker, tally: Tally) {
        val uploaded = remoteSeen[me]?.get(sticker.id)
        val now = System.currentTimeMillis()
        when {
            local.find(me, sticker.id) != null -> tally.duplicates++
            // Already in the account (added on another phone): only the local copy was missing
            uploaded != null -> {
                local.add(me, sticker, uploaded.url, now)
                tally.duplicates++
            }
            collectionSize(me) >= MAX_STICKERS -> tally.full = true
            else -> {
                if (local.add(me, sticker, url = null, now = now)) {
                    tally.added++
                    enqueueUpload(me, sticker.id)
                } else {
                    tally.duplicates++
                }
            }
        }
    }

    private fun collectionSize(me: String): Int {
        val ids = HashSet<String>()
        local.all(me).mapTo(ids) { it.id }
        remoteSeen[me]?.keys?.let(ids::addAll)
        return ids.size
    }

    override suspend fun addFromUrl(url: String): Sticker {
        chatSession.ensureSignedIn()
        val me = requireMe()
        // Stickers only ever live in this app's own Storage; anything else is not one
        val source = try {
            storage.getReferenceFromUrl(url.trim())
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException(ERROR_NOT_A_STICKER)
        }
        val bytes = try {
            withTimeout(TRANSFER_TIMEOUT_MS) { source.getBytes(MAX_DOWNLOAD_BYTES).await() }
        } catch (e: TimeoutCancellationException) {
            throw ChatUnavailableException(ChatErrors.OFFLINE, cause = e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't download a sticker", e)
            throw ChatUnavailableException(ERROR_SAVE, cause = e)
        }
        return withContext(Dispatchers.IO) {
            val prepared = try {
                StickerCodec.prepare(bytes)
            } catch (e: IOException) {
                throw IllegalArgumentException(ERROR_NOT_A_STICKER)
            }
            val now = System.currentTimeMillis()
            val uploaded = remoteSeen[me]?.get(prepared.id)
            when {
                local.find(me, prepared.id) != null -> local.touch(me, prepared.id, now) // already mine: to the front
                uploaded != null -> local.add(me, prepared, uploaded.url, now)
                collectionSize(me) >= MAX_STICKERS -> throw IllegalStateException(ERROR_FULL)
                else -> if (local.add(me, prepared, url = null, now = now)) enqueueUpload(me, prepared.id)
            }
            val entry = local.find(me, prepared.id) ?: throw IllegalStateException(ERROR_SAVE)
            Sticker(
                id = entry.id,
                url = entry.url.orEmpty(),
                width = entry.width,
                height = entry.height,
                animated = entry.animated,
                addedAt = entry.addedAt,
                usedAt = entry.usedAt,
                localPath = local.file(me, entry).path,
                pending = entry.url == null,
            )
        }
    }

    override suspend fun remove(sticker: Sticker) {
        val me = requireMe()
        withContext(Dispatchers.IO) { local.remove(me, sticker.id) }
        // Queued by Firestore when offline, so it is not waited for. A sticker that never reached the account
        // has no document, which makes this a harmless no-op.
        try {
            stickers(me).document(sticker.id).delete()
                .addOnFailureListener { Log.w(TAG, "Couldn't remove a sticker from the account: ${it.message}") }
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't remove a sticker from the account", e)
        }
    }

    override suspend fun markUsed(sticker: Sticker) {
        try {
            val me = currentUsername() ?: return
            withContext(Dispatchers.IO) { local.touch(me, sticker.id, System.currentTimeMillis()) }
            // Other phones follow through the account, once the sticker is there
            if (remoteSeen[me]?.containsKey(sticker.id) == true) {
                stickers(me).document(sticker.id).update(F_USED_AT, FieldValue.serverTimestamp())
                    .addOnFailureListener { Log.w(TAG, "Couldn't mark a sticker as used: ${it.message}") }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't mark a sticker as used", e)
        }
    }

    // ------------------------------------------------------------------------------------------------ uploading

    override suspend fun urlFor(sticker: Sticker): String {
        if (sticker.url.isNotBlank()) return sticker.url
        val me = requireMe()
        return try {
            // Straight to the upload, past the stickers still waiting for a slot: this one is being sent
            withContext(Dispatchers.IO) { upload(me, sticker.id) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ChatUnavailableException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't upload a sticker that is being sent", e)
            throw ChatUnavailableException(ERROR_SEND, cause = e)
        }
    }

    private fun resumeUploads(me: String) {
        local.all(me).forEach { if (it.url == null) enqueueUpload(me, it.id) }
    }

    // Background upload of one sticker: a few run at a time, and a failed one is tried again a little later
    private fun enqueueUpload(me: String, id: String) {
        val key = "$me/$id"
        if (!queued.add(key)) return
        appScope.launch {
            try {
                uploadSlots.withPermit {
                    var attempt = 0
                    while (true) {
                        try {
                            upload(me, id)
                            break
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            // Still on the phone and still listed: the next time the stickers are opened tries again
                            if (attempt >= RETRY_DELAYS_MS.size || local.find(me, id) == null) {
                                Log.w(TAG, "A sticker stays on the phone only for now: ${e.message}")
                                break
                            }
                            delay(RETRY_DELAYS_MS[attempt++])
                        }
                    }
                }
            } finally {
                queued.remove(key)
            }
        }
    }

    // Uploads the sticker unless it already has its URL, and returns the URL. Safe to call from several places.
    private suspend fun upload(me: String, id: String): String {
        val lock = uploadLocks.getOrPut("$me/$id") { Mutex() }
        return lock.withLock {
            val entry = local.find(me, id) ?: throw IOException("This sticker was removed")
            entry.url?.let { return@withLock it }
            remoteSeen[me]?.get(id)?.url?.let { known ->
                local.setUrl(me, id, known)
                return@withLock known
            }
            chatSession.ensureSignedIn()
            val bytes = local.file(me, entry).readBytes()
            val format = StickerFormat.entries.firstOrNull { it.extension == entry.extension } ?: StickerFormat.WEBP
            val ref = storage.reference.child("$STORAGE_ROOT/$me/$id.${entry.extension}")
            val task = ref.putBytes(bytes, StorageMetadata.Builder().setContentType(format.contentType).build())
            val url = try {
                withTimeout(TRANSFER_TIMEOUT_MS) {
                    task.await()
                    ref.downloadUrl.await().toString()
                }
            } catch (e: TimeoutCancellationException) {
                task.cancel()
                throw ChatUnavailableException(ChatErrors.OFFLINE, cause = e)
            } catch (e: CancellationException) {
                task.cancel()
                throw e
            }
            // Removed while it was uploading: it must not come back through the account
            if (local.find(me, id) == null) throw IOException("This sticker was removed")
            local.setUrl(me, id, url)
            val data = hashMapOf<String, Any?>(
                F_URL to url,
                F_WIDTH to entry.width,
                F_HEIGHT to entry.height,
                F_ANIMATED to entry.animated,
                F_ADDED_AT to FieldValue.serverTimestamp(),
                F_USED_AT to FieldValue.serverTimestamp(),
            )
            // The account's record of it. Firestore keeps the write while offline, so nothing waits for it.
            stickers(me).document(id).set(data)
                .addOnFailureListener { Log.w(TAG, "Couldn't record a sticker in the account: ${it.message}") }
            url
        }
    }

    // ------------------------------------------------------------------------------------------------ folders

    override fun whatsAppFolderHint(): Uri? {
        // The picker only takes a starting folder from Android 8 on
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null
        val business = !isInstalled(WHATSAPP) && isInstalled(WHATSAPP_BUSINESS)
        // Android 11 moved every app's shared media into Android/media/<package>
        val scoped = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
        val path = when {
            scoped && business -> "Android/media/$WHATSAPP_BUSINESS/WhatsApp Business/Media/WhatsApp Business Stickers"
            scoped -> "Android/media/$WHATSAPP/WhatsApp/Media/WhatsApp Stickers"
            business -> "WhatsApp Business/Media/WhatsApp Business Stickers"
            else -> "WhatsApp/Media/WhatsApp Stickers"
        }
        return DocumentsContract.buildDocumentUri(EXTERNAL_STORAGE_AUTHORITY, "primary:$path")
    }

    override fun rememberedFolder(): Uri? = try {
        val saved = prefs().getString(KEY_FOLDER, null)?.let(Uri::parse)
        saved?.takeIf { uri ->
            context.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }
        }
    } catch (e: Exception) {
        null
    }

    override fun rememberFolder(tree: Uri) {
        try {
            context.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            prefs().edit().putString(KEY_FOLDER, tree.toString()).apply()
        } catch (e: Exception) {
            // The grant then lasts until the app is closed, which is enough for this import
            Log.w(TAG, "Couldn't keep the folder permission", e)
        }
    }

    override suspend fun listFolder(tree: Uri): List<StickerCandidate> = withContext(Dispatchers.IO) {
        val found = ArrayList<StickerCandidate>()
        // Folders still to look into, with their depth below the picked folder
        val pending = ArrayList<Pair<String, Int>>()
        try {
            pending.add(DocumentsContract.getTreeDocumentId(tree) to 0)
            var next = 0
            while (next < pending.size && next < MAX_FOLDERS && found.size < MAX_CANDIDATES) {
                coroutineContext.ensureActive()
                val (folderId, depth) = pending[next++]
                val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, folderId)
                context.contentResolver.query(children, FOLDER_COLUMNS, null, null, null)?.use { cursor ->
                    while (cursor.moveToNext() && found.size < MAX_CANDIDATES) {
                        val id = cursor.getString(0) ?: continue
                        val name = cursor.getString(1).orEmpty()
                        val mime = cursor.getString(2).orEmpty()
                        val size = if (cursor.isNull(3)) 0L else cursor.getLong(3)
                        val modified = if (cursor.isNull(4)) 0L else cursor.getLong(4)
                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            if (depth < MAX_DEPTH && leadsToStickers(name)) pending.add(id to depth + 1)
                        } else if (isStickerFile(name, mime) && size in 1..StickerCodec.MAX_ANIMATED_BYTES.toLong()) {
                            found += StickerCandidate(DocumentsContract.buildDocumentUriUsingTree(tree, id), name, modified)
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: SecurityException) {
            throw IOException("Artistry can't open this folder any more. Choose it again.", e)
        } catch (e: IllegalArgumentException) {
            throw IOException("This folder can't be opened.", e)
        }
        found.sortedByDescending { it.modifiedAt }
    }

    // A picked parent folder (WhatsApp, Media, ...) is followed down to its sticker folders, and only those
    private fun leadsToStickers(folder: String): Boolean {
        val name = folder.lowercase()
        return "sticker" in name || name in PATH_TO_STICKERS
    }

    // WhatsApp keeps stickers as .webp files
    private fun isStickerFile(name: String, mime: String): Boolean =
        mime.equals("image/webp", ignoreCase = true) || name.endsWith(".webp", ignoreCase = true)

    private fun isInstalled(packageName: String): Boolean = try {
        context.packageManager.getPackageInfo(packageName, 0)
        true
    } catch (e: PackageManager.NameNotFoundException) {
        false
    } catch (e: Exception) {
        false
    }

    private fun prefs() = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ------------------------------------------------------------------------------------------------ helpers

    private fun stickers(me: String): CollectionReference =
        db.collection(C_USERS).document(me).collection(C_STICKERS)

    private fun currentUsername(): String? = secureStorage.getUserId()?.trim()?.takeIf { it.isNotEmpty() }

    private fun requireMe(): String = currentUsername() ?: throw ChatUnavailableException(ChatErrors.SIGNED_OUT)

    private fun DocumentSnapshot.toSticker(): Sticker? {
        val url = getString(F_URL)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val estimate = DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
        val added = (get(F_ADDED_AT, estimate) as? Timestamp)?.toDate()?.time ?: 0L
        return Sticker(
            id = id,
            url = url,
            width = (get(F_WIDTH) as? Number)?.toInt()?.takeIf { it > 0 } ?: StickerCodec.MAX_SIDE,
            height = (get(F_HEIGHT) as? Number)?.toInt()?.takeIf { it > 0 } ?: StickerCodec.MAX_SIDE,
            animated = get(F_ANIMATED) == true,
            addedAt = added,
            usedAt = (get(F_USED_AT, estimate) as? Timestamp)?.toDate()?.time ?: added,
        )
    }

    // Fills `buffer` as far as the stream goes; returns how many bytes it got
    private fun readInto(stream: InputStream, buffer: ByteArray): Int {
        var total = 0
        while (total < buffer.size) {
            val read = stream.read(buffer, total, buffer.size - total)
            if (read < 0) break
            total += read
        }
        return total
    }

    // The whole stream, or null when it holds more than `max` bytes
    private fun readCapped(stream: InputStream, max: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val read = stream.read(buffer)
            if (read < 0) break
            if (out.size() + read > max) return null
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private companion object {
        const val TAG = "Stickers"
        const val C_USERS = "users"
        const val C_STICKERS = "stickers"
        const val STORAGE_ROOT = "stickers"
        const val F_URL = "url"
        const val F_WIDTH = "width"
        const val F_HEIGHT = "height"
        const val F_ANIMATED = "animated"
        const val F_ADDED_AT = "addedAt"
        const val F_USED_AT = "usedAt"

        const val MAX_STICKERS = 300
        const val MAX_PACK_ENTRIES = 150
        // A little above what a sticker can be, so a slightly larger legacy file still copies
        const val MAX_DOWNLOAD_BYTES = 2L * 1024 * 1024
        const val HEAD_BYTES = 4
        const val TRANSFER_TIMEOUT_MS = 45_000L
        const val PARALLEL_UPLOADS = 4
        val RETRY_DELAYS_MS = longArrayOf(3_000L, 10_000L)

        const val MAX_CANDIDATES = 800
        const val MAX_FOLDERS = 30
        const val MAX_DEPTH = 4
        const val WHATSAPP = "com.whatsapp"
        const val WHATSAPP_BUSINESS = "com.whatsapp.w4b"
        const val EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"
        val PATH_TO_STICKERS = setOf("whatsapp", "whatsapp business", "media", WHATSAPP, WHATSAPP_BUSINESS)
        val FOLDER_COLUMNS = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )

        const val PREFS = "stickers_prefs"
        const val KEY_FOLDER = "whatsapp_folder"

        const val ERROR_SAVE = "Couldn't save this sticker. Check your connection and try again."
        const val ERROR_SEND = "Couldn't send this sticker. Check your connection and try again."
        const val ERROR_NOT_A_STICKER = "This sticker can't be saved."
        const val ERROR_FULL = "Your sticker collection is full. Remove some stickers first."
    }
}
