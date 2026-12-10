package com.orion.templete.data.repository

import com.orion.templete.data.local.entity.FavouriteOutboxEntity

/** Flushes the favourites outbox. Pure logic over [FavouritesRemote] and the store, so it can be tested. */
class FavouritesOutboxSync(
    private val remote: FavouritesRemote,
    private val store: FavouritesOfflineStore,
    private val userId: String?
) {
    /** Returns true when any operation failed and should be retried. */
    suspend fun run(): Boolean {
        var failed = false
        for (op in store.pendingOps()) {
            val ok = try {
                when (op.op) {
                    FavouriteOutboxEntity.OP_ADD -> add(op)
                    else -> remove(op)
                }
            } catch (t: Throwable) {
                false
            }
            if (!ok) {
                store.noteOpFailed(op)
                failed = true
            }
        }
        return failed
    }

    private suspend fun add(op: FavouriteOutboxEntity): Boolean {
        val collectionId = op.collectionId ?: return true.also { store.dropOp(op) } // cannot be routed
        return when (remote.add(collectionId, op.artworkId)) {
            is RemoteResult.Ok<*> -> true.also { store.confirmSynced(op) }
            else -> false
        }
    }

    private suspend fun remove(op: FavouriteOutboxEntity): Boolean {
        val collectionId = op.collectionId ?: return true.also { store.dropOp(op) } // legacy op with no collection
        if (userId.isNullOrBlank()) return false
        val collections = (remote.collectionIds(userId) as? RemoteResult.Ok<List<String>>)?.value ?: return false
        var heldElsewhere = false
        var heldHere = false
        for (id in collections) {
            val artworks = (remote.artworkIdsIn(id) as? RemoteResult.Ok<List<String>>)?.value ?: return false
            if (op.artworkId in artworks) {
                if (id == collectionId) heldHere = true else heldElsewhere = true
            }
        }
        if (heldHere && remote.remove(collectionId, op.artworkId) !is RemoteResult.Ok<*>) return false
        store.confirmRemoval(op, heldElsewhere)
        return true
    }
}

/** Result of removing an artwork from a collection on the collection screen. */
enum class RemovalOutcome { REMOVED, QUEUED_OFFLINE, REFUSED }

class FavouriteRemoval(private val remote: FavouritesRemote, private val store: FavouritesOfflineStore) {
    suspend fun remove(collectionId: String, artworkId: String): RemovalOutcome =
        when (remote.remove(collectionId, artworkId)) {
            // Still queue it: the sync step settles the local row from server data in one place
            is RemoteResult.Ok<*> -> RemovalOutcome.REMOVED.also { store.removeFromCollection(artworkId, collectionId) }
            RemoteResult.NoResponse -> RemovalOutcome.QUEUED_OFFLINE.also { store.removeFromCollection(artworkId, collectionId) }
            RemoteResult.ServerError -> RemovalOutcome.REFUSED
        }
}
