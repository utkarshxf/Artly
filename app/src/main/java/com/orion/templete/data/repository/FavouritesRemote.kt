package com.orion.templete.data.repository

import com.orion.templete.data.network.ApiService
import java.io.IOException

/** What a call to the backend came back with. */
sealed interface RemoteResult<out T> {
    data class Ok<T>(val value: T) : RemoteResult<T>
    /** The server answered with an error. */
    object ServerError : RemoteResult<Nothing>
    /** No answer at all: offline, timeout. */
    object NoResponse : RemoteResult<Nothing>
}

/** The four backend calls the favourites outbox needs, so the logic around them can be tested with a fake. */
interface FavouritesRemote {
    suspend fun collectionIds(userId: String): RemoteResult<List<String>>
    suspend fun artworkIdsIn(collectionId: String): RemoteResult<List<String>>
    suspend fun add(collectionId: String, artworkId: String): RemoteResult<Unit>
    suspend fun remove(collectionId: String, artworkId: String): RemoteResult<Unit>
}

class ApiFavouritesRemote(private val api: ApiService) : FavouritesRemote {
    private suspend fun <T> call(block: suspend () -> retrofit2.Response<T>, map: (T?) -> RemoteResult<*>): RemoteResult<*> =
        try {
            val r = block()
            if (r.isSuccessful) map(r.body()) else RemoteResult.ServerError
        } catch (e: IOException) {
            RemoteResult.NoResponse
        }

    @Suppress("UNCHECKED_CAST")
    override suspend fun collectionIds(userId: String) =
        call({ api.getFavoritesByUserId(userId) }) { RemoteResult.Ok(it.orEmpty().mapNotNull { f -> f.id }) } as RemoteResult<List<String>>

    @Suppress("UNCHECKED_CAST")
    override suspend fun artworkIdsIn(collectionId: String) =
        call({ api.getArtworkByFavoriteId(collectionId) }) { RemoteResult.Ok(it.orEmpty().mapNotNull { a -> a.id }) } as RemoteResult<List<String>>

    @Suppress("UNCHECKED_CAST")
    override suspend fun add(collectionId: String, artworkId: String) =
        call({ api.saveOnFavorites(collectionId, artworkId) }) { RemoteResult.Ok(Unit) } as RemoteResult<Unit>

    @Suppress("UNCHECKED_CAST")
    override suspend fun remove(collectionId: String, artworkId: String) =
        call({ api.removeArtworkFromFavorites(collectionId, artworkId) }) { RemoteResult.Ok(Unit) } as RemoteResult<Unit>
}
