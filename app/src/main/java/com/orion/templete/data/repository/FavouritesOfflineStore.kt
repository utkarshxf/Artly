package com.orion.templete.data.repository

import com.orion.templete.data.local.dao.FavouriteDao
import com.orion.templete.data.local.entity.FavouriteEntity
import com.orion.templete.data.local.entity.FavouriteOutboxEntity
import com.orion.templete.data.model.artwork_model.ArtworkDTO
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Local source of truth for favourite artworks (offline favourites feature).
 *
 * Every change is written here first and queued in the outbox; a later sync
 * slice flushes pending ops to the backend when the network is available.
 * This class never touches the network, so favourites keep working fully
 * offline.
 */
@Singleton
class FavouritesOfflineStore @Inject constructor(
    private val dao: FavouriteDao
) {
    fun observeFavourites(): Flow<List<FavouriteEntity>> = dao.observeFavourites()

    suspend fun isFavourite(artworkId: String): Boolean =
        dao.getById(artworkId)?.let { it.syncState != FavouriteEntity.PENDING_REMOVE } == true

    /**
     * Records a favourite locally. When [synced] is true the backend already
     * has it (the online save just succeeded); otherwise an ADD op is queued
     * in the outbox with the collection the user picked.
     */
    suspend fun markFavourite(artwork: ArtworkDTO, collectionId: String? = null, synced: Boolean = false) {
        val id = artwork.id ?: return
        val now = System.currentTimeMillis()
        val existing = dao.getById(id)
        val existingState = existing?.syncState
        // Re-adding something that was waiting for removal cancels that removal: the server still has it
        val readded = existingState == FavouriteEntity.PENDING_REMOVE
        val newState = when {
            synced || existingState == FavouriteEntity.SYNCED || readded -> FavouriteEntity.SYNCED
            else -> FavouriteEntity.PENDING_ADD
        }
        dao.upsert(
            FavouriteEntity(
                artworkId = id,
                // A caller that only has the id (or a partial artwork) must not wipe what the row
                // already knows, or the offline copy can never be fetched and the flags go false
                title = artwork.title ?: existing?.title ?: "",
                artist = artwork.artist ?: existing?.artist ?: "",
                imageUrl = artwork.imageUrl ?: existing?.imageUrl ?: "",
                imageUrlCompressed = artwork.image_url_compressed ?: existing?.imageUrlCompressed,
                canSave = artwork.canSave ?: existing?.canSave ?: false,
                canSetWallpaper = artwork.canSetWallpaper ?: existing?.canSetWallpaper ?: false,
                addedAt = existing?.addedAt ?: now,
                lastViewedAt = now,
                syncState = newState,
                localPath = existing?.localPath,
                localBytes = existing?.localBytes ?: 0,
                offlineState = existing?.offlineState ?: FavouriteEntity.OFFLINE_QUEUED
            )
        )
        if (readded) dao.deleteOutboxOps(id, FavouriteOutboxEntity.OP_REMOVE)
        if (collectionId != null) {
            // A re-add to this collection cancels its queued removal; other collections are untouched
            dao.deleteOutboxOpFor(id, FavouriteOutboxEntity.OP_REMOVE, collectionId)
            // Queue the save whenever the server was not told, even if another collection already holds it
            if (!synced && !dao.hasOutboxOp(id, FavouriteOutboxEntity.OP_ADD, collectionId)) {
                dao.insertOutbox(
                    FavouriteOutboxEntity(
                        artworkId = id,
                        op = FavouriteOutboxEntity.OP_ADD,
                        collectionId = collectionId,
                        createdAt = now
                    )
                )
            }
        } else if (!synced && newState == FavouriteEntity.PENDING_ADD && existingState != FavouriteEntity.PENDING_ADD) {
            dao.insertOutbox(
                FavouriteOutboxEntity(artworkId = id, op = FavouriteOutboxEntity.OP_ADD, collectionId = null, createdAt = now)
            )
        }
    }

    /** Removes the artwork from one collection. Replaces the old whole-artwork removal. */
    suspend fun removeFromCollection(artworkId: String, collectionId: String) =
        dao.removeFromCollection(artworkId, collectionId, System.currentTimeMillis())

    /** Artwork ids whose removal from [collectionId] is queued but not yet confirmed by the server. */
    suspend fun pendingRemovals(collectionId: String): Set<String> = dao.pendingRemovalIds(collectionId).toSet()

    /** The server confirmed a removal. [heldElsewhere] is true when another collection still holds the artwork. */
    suspend fun confirmRemoval(op: FavouriteOutboxEntity, heldElsewhere: Boolean) =
        dao.settleRemoval(op.id, op.artworkId, heldElsewhere)

    suspend fun pendingOps(): List<FavouriteOutboxEntity> = dao.pendingOps()

    /** Called by the sync slice after the backend confirms an op. */
    suspend fun confirmSynced(op: FavouriteOutboxEntity) {
        // The user may have re-added or removed the artwork while the request was in flight; the op
        // is gone from the outbox by then, so this confirmation must not touch the row
        if (dao.pendingOps().none { it.id == op.id }) return
        when (op.op) {
            FavouriteOutboxEntity.OP_ADD -> dao.updateSyncState(op.artworkId, FavouriteEntity.SYNCED)
            FavouriteOutboxEntity.OP_REMOVE -> return
        }
        dao.deleteOutboxOp(op.id)
    }

    /** Drops an op that cannot be routed. */
    suspend fun dropOp(op: FavouriteOutboxEntity) = dao.deleteOutboxOp(op.id)

    suspend fun noteOpFailed(op: FavouriteOutboxEntity) = dao.incrementOutboxAttempts(op.id)

    /** Slice B: record a downloaded offline copy and evict LRU copies over the cap. */
    suspend fun recordOfflineCopy(artworkId: String, path: String, bytes: Long, capBytes: Long): List<FavouriteEntity> {
        dao.updateOfflineCopy(artworkId, FavouriteEntity.OFFLINE_READY, path, bytes)
        val evicted = mutableListOf<FavouriteEntity>()
        while (dao.totalLocalBytes() > capBytes) {
            val victim = dao.readyOldestFirst().firstOrNull { it.artworkId != artworkId } ?: break
            dao.updateOfflineCopy(victim.artworkId, FavouriteEntity.OFFLINE_EVICTED, null, 0)
            evicted.add(victim)
        }
        return evicted
    }

    /** Launch cleanup: the file for a READY row went missing; drop the stale reference. */
    suspend fun recordMissingCopy(artworkId: String) =
        dao.updateOfflineCopy(artworkId, FavouriteEntity.OFFLINE_NONE, null, 0)

    suspend fun touch(artworkId: String) = dao.touch(artworkId, System.currentTimeMillis())

    suspend fun readyCopies(): List<FavouriteEntity> = dao.readyCopies()
}
