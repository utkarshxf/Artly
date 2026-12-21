package com.orion.templete.presentation.chat.stickers

import android.net.Uri
import android.util.Log
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.orion.templete.data.model.chat.Sticker
import com.orion.templete.domain.repository.chat.StickerCandidate
import com.orion.templete.domain.repository.chat.StickerImportResult
import com.orion.templete.domain.repository.chat.StickerRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

// The sticker panel of a chat: my collection, and the ways stickers get into it
@Immutable
sealed interface StickerCollectionUi {
    @Immutable
    data object Loading : StickerCollectionUi

    @Immutable
    data class Ready(val stickers: List<Sticker>) : StickerCollectionUi

    @Immutable
    data class Error(val message: String) : StickerCollectionUi
}

// An import in progress. total = how many were chosen; null when that isn't known up front (a pack file)
@Immutable
data class StickerImportUi(val done: Int, val total: Int?)

// The stickers found in a folder the user opened (WhatsApp's), to choose from
@Immutable
data class StickerFolderUi(
    val loading: Boolean,
    val candidates: List<StickerCandidate> = emptyList(),
    val error: String? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class StickerViewModel @Inject constructor(
    private val repository: StickerRepository,
) : ViewModel() {

    private val reload = MutableStateFlow(0)

    // Only listens while the panel is open
    val collection: StateFlow<StickerCollectionUi> = reload
        .flatMapLatest {
            repository.observeStickers()
                .map<List<Sticker>, StickerCollectionUi> { StickerCollectionUi.Ready(it) }
                .onStart { emit(StickerCollectionUi.Loading) }
                .catch { e ->
                    if (e is CancellationException) throw e
                    Log.w(TAG, "The sticker collection couldn't be loaded", e)
                    emit(StickerCollectionUi.Error(e.message?.takeIf { it.isNotBlank() } ?: ERROR_LOAD))
                }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), StickerCollectionUi.Loading)

    private val _importing = MutableStateFlow<StickerImportUi?>(null)
    val importing: StateFlow<StickerImportUi?> = _importing.asStateFlow()

    private val _folder = MutableStateFlow<StickerFolderUi?>(null)
    val folder: StateFlow<StickerFolderUi?> = _folder.asStateFlow()

    // One-line results ("12 stickers added"); the screen decides where to show them
    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages: Flow<String> = _messages.receiveAsFlow()

    private var importJob: Job? = null
    private var folderJob: Job? = null

    fun retry() {
        reload.value++
    }

    // Picked files: pictures and ".wastickers" packs
    fun importFiles(uris: List<Uri>) = import(uris, total = null, fromFolder = false)

    // Stickers ticked in the folder view
    fun importCandidates(uris: List<Uri>) = import(uris, total = uris.size, fromFolder = true)

    private fun import(uris: List<Uri>, total: Int?, fromFolder: Boolean) {
        if (uris.isEmpty() || importJob?.isActive == true) return
        _importing.value = StickerImportUi(done = 0, total = total)
        importJob = viewModelScope.launch {
            try {
                val result = repository.importFiles(uris) { done ->
                    _importing.value = StickerImportUi(done = done, total = total)
                }
                if (fromFolder && (result.added > 0 || result.duplicates > 0)) closeFolder()
                _messages.trySend(summary(result))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Importing stickers failed", e)
                _messages.trySend(e.message?.takeIf { it.isNotBlank() } ?: ERROR_IMPORT)
            } finally {
                _importing.value = null
            }
        }
    }

    // Where the folder picker should open for WhatsApp's stickers (null = wherever it opens by itself)
    fun whatsAppFolderHint(): Uri? = repository.whatsAppFolderHint()

    // The folder granted on an earlier visit, so the picker is only needed once
    fun rememberedFolder(): Uri? = repository.rememberedFolder()

    fun openFolder(tree: Uri, justPicked: Boolean) {
        if (justPicked) repository.rememberFolder(tree)
        folderJob?.cancel()
        _folder.value = StickerFolderUi(loading = true)
        folderJob = viewModelScope.launch {
            try {
                _folder.value = StickerFolderUi(loading = false, candidates = repository.listFolder(tree))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "The sticker folder couldn't be read", e)
                _folder.value = StickerFolderUi(
                    loading = false,
                    error = e.message?.takeIf { it.isNotBlank() } ?: "This folder can't be opened.",
                )
            }
        }
    }

    fun closeFolder() {
        folderJob?.cancel()
        _folder.value = null
    }

    fun remove(sticker: Sticker) {
        viewModelScope.launch {
            try {
                repository.remove(sticker)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Removing a sticker failed", e)
                _messages.trySend("Couldn't remove this sticker. Try again.")
            }
        }
    }

    // "Add to stickers" on a sticker someone sent
    fun saveFromMessage(url: String) {
        viewModelScope.launch {
            try {
                repository.addFromUrl(url)
                _messages.trySend("Added to your stickers.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Saving a sticker failed", e)
                _messages.trySend(e.message?.takeIf { it.isNotBlank() } ?: "Couldn't save this sticker. Try again.")
            }
        }
    }

    // A sent sticker moves to the front of the collection
    fun onSent(sticker: Sticker) {
        viewModelScope.launch { repository.markUsed(sticker) }
    }

    private fun summary(result: StickerImportResult): String {
        val added = if (result.added == 1) "1 sticker added" else "${result.added} stickers added"
        return when {
            result.added > 0 && result.full -> "$added. Your collection is full now."
            result.added > 0 && result.failed > 0 -> "$added; ${result.failed} couldn't be added."
            result.added > 0 -> "$added."
            result.full -> "Your sticker collection is full. Remove some stickers first."
            result.duplicates > 0 && result.failed == 0 ->
                if (result.duplicates == 1) "That sticker is already in your collection."
                else "Those stickers are already in your collection."
            else -> "No stickers could be added from that. Try WebP, PNG, JPEG or GIF files."
        }
    }

    private companion object {
        const val TAG = "Stickers"
        const val ERROR_LOAD = "Your stickers couldn't be loaded. Try again."
        const val ERROR_IMPORT = "Couldn't add those stickers. Check your connection and try again."
    }
}
