package com.orion.templete.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.orion.templete.data.local.entity.FavouriteEntity
import com.orion.templete.data.local.entity.FavouriteOutboxEntity
import kotlinx.coroutines.flow.Flow

@Dao
abstract class FavouriteDao {

    @Query("SELECT * FROM favourite_artworks WHERE syncState != 'PENDING_REMOVE' ORDER BY addedAt DESC")
    abstract fun observeFavourites(): Flow<List<FavouriteEntity>>

    @Query("SELECT * FROM favourite_artworks WHERE artworkId = :artworkId")
    abstract suspend fun getById(artworkId: String): FavouriteEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsert(entity: FavouriteEntity)

    @Query("UPDATE favourite_artworks SET syncState = :syncState WHERE artworkId = :artworkId")
    abstract suspend fun updateSyncState(artworkId: String, syncState: String)

    @Query("UPDATE favourite_artworks SET offlineState = :offlineState, localPath = :localPath, localBytes = :localBytes WHERE artworkId = :artworkId")
    abstract suspend fun updateOfflineCopy(artworkId: String, offlineState: String, localPath: String?, localBytes: Long)

    @Query("UPDATE favourite_artworks SET lastViewedAt = :lastViewedAt WHERE artworkId = :artworkId")
    abstract suspend fun touch(artworkId: String, lastViewedAt: Long)

    @Query("DELETE FROM favourite_artworks WHERE artworkId = :artworkId")
    abstract suspend fun delete(artworkId: String)

    @Query("SELECT COALESCE(SUM(localBytes), 0) FROM favourite_artworks WHERE offlineState = 'READY'")
    abstract suspend fun totalLocalBytes(): Long

    @Query("SELECT * FROM favourite_artworks WHERE offlineState = 'READY' ORDER BY lastViewedAt ASC")
    abstract suspend fun readyOldestFirst(): List<FavouriteEntity>

    @Query("SELECT * FROM favourite_artworks WHERE offlineState = 'READY'")
    abstract suspend fun readyCopies(): List<FavouriteEntity>

    // Outbox

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertOutbox(op: FavouriteOutboxEntity): Long

    @Query("SELECT * FROM favourite_outbox ORDER BY createdAt ASC")
    abstract suspend fun pendingOps(): List<FavouriteOutboxEntity>

    @Query("DELETE FROM favourite_outbox WHERE id = :id")
    abstract suspend fun deleteOutboxOp(id: Long)

    @Query("DELETE FROM favourite_outbox WHERE artworkId = :artworkId AND op = :op")
    abstract suspend fun deleteOutboxOps(artworkId: String, op: String)

    @Query("UPDATE favourite_outbox SET attempts = attempts + 1 WHERE id = :id")
    abstract suspend fun incrementOutboxAttempts(id: Long)

    @Query("SELECT COUNT(*) > 0 FROM favourite_outbox WHERE artworkId = :artworkId AND op = :op AND collectionId = :collectionId")
    abstract suspend fun hasOutboxOp(artworkId: String, op: String, collectionId: String): Boolean

    @Query("SELECT COUNT(*) FROM favourite_outbox WHERE artworkId = :artworkId AND op = :op")
    abstract suspend fun countOutboxOps(artworkId: String, op: String): Int

    @Query("DELETE FROM favourite_outbox WHERE artworkId = :artworkId AND op = :op AND collectionId = :collectionId")
    abstract suspend fun deleteOutboxOpFor(artworkId: String, op: String, collectionId: String)

    @Query("SELECT artworkId FROM favourite_outbox WHERE op = 'REMOVE' AND collectionId = :collectionId")
    abstract suspend fun pendingRemovalIds(collectionId: String): List<String>

    /**
     * Removal of one artwork from one collection, in one transaction. The row stays: with one
     * row per artwork the device cannot know whether another collection still holds it, so the
     * sync step decides that from server data.
     */
    @Transaction
    open suspend fun removeFromCollection(artworkId: String, collectionId: String, now: Long) {
        val row = getById(artworkId) ?: return
        if (hasOutboxOp(artworkId, "ADD", collectionId)) {
            // The server never saw this save: cancel it. Nothing to remove there.
            deleteOutboxOpFor(artworkId, "ADD", collectionId)
            if (row.syncState == FavouriteEntity.PENDING_ADD && countOutboxOps(artworkId, "ADD") == 0) delete(artworkId)
            return
        }
        if (!hasOutboxOp(artworkId, "REMOVE", collectionId)) {
            insertOutbox(FavouriteOutboxEntity(artworkId = artworkId, op = "REMOVE", collectionId = collectionId, createdAt = now))
        }
    }

    /** Settles a confirmed removal: drop the op, and the row only if no collection and no queued add still needs it. */
    @Transaction
    open suspend fun settleRemoval(opId: Long, artworkId: String, heldElsewhere: Boolean) {
        if (pendingOps().none { it.id == opId }) return
        deleteOutboxOp(opId)
        if (!heldElsewhere && countOutboxOps(artworkId, "ADD") == 0) delete(artworkId)
    }
}
