package com.orion.templete

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.orion.templete.data.local.AppDatabase
import com.orion.templete.data.local.entity.FavouriteEntity
import com.orion.templete.data.local.entity.FavouriteOutboxEntity
import com.orion.templete.data.model.artwork_model.ArtworkDTO
import com.orion.templete.data.repository.FavouritesOfflineStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Host-level checks for the favourites outbox rules. Not device evidence. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class FavouritesStoreHostTest {
    private lateinit var db: AppDatabase
    private lateinit var store: FavouritesOfflineStore

    @Before fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries().build()
        store = FavouritesOfflineStore(db.favouriteDao())
    }

    @After fun tearDown() = db.close()

    private fun artwork(id: String) = ArtworkDTO(
        id = id,
        title = "T$id",
        artist = "A$id",
        imageUrl = "https://example.test/$id.jpg",
        canSave = true,
        canSetWallpaper = true
    )

    private suspend fun ops(op: String) = store.pendingOps().filter { it.op == op }

    @Test fun addThenRemoveBeforeAnySyncLeavesNothingQueued() = runBlocking {
        store.markFavourite(artwork("a"), collectionId = "A")
        assertEquals(1, store.pendingOps().size)
        store.removeFromCollection("a", "A")
        assertTrue("nothing should be sent for a save the server never saw", store.pendingOps().isEmpty())
        assertNull(db.favouriteDao().getById("a"))
    }

    @Test fun removingASyncedFavouriteQueuesOneRemoveForThatCollectionAndKeepsTheRow() = runBlocking {
        store.markFavourite(artwork("a"), collectionId = "A", synced = true)
        store.removeFromCollection("a", "A")
        store.removeFromCollection("a", "A")
        val removes = ops(FavouriteOutboxEntity.OP_REMOVE)
        assertEquals(1, removes.size)
        assertEquals("A", removes[0].collectionId)
        assertEquals(FavouriteEntity.SYNCED, db.favouriteDao().getById("a")?.syncState)
        assertEquals(setOf("a"), store.pendingRemovals("A"))
        assertTrue(store.pendingRemovals("B").isEmpty())
    }

    @Test fun cancellingOneQueuedAddKeepsTheOther() = runBlocking {
        store.markFavourite(artwork("a"), collectionId = "A")
        store.markFavourite(artwork("a"), collectionId = "B")
        store.removeFromCollection("a", "A")
        val adds = ops(FavouriteOutboxEntity.OP_ADD)
        assertEquals(listOf("B"), adds.map { it.collectionId })
        assertTrue(ops(FavouriteOutboxEntity.OP_REMOVE).isEmpty())
        assertEquals("the row is still needed for B", "a", db.favouriteDao().getById("a")?.artworkId)
    }

    @Test fun readdingToTheSameCollectionCancelsItsRemoveButNotAnotherCollectionsRemove() = runBlocking {
        store.markFavourite(artwork("a"), collectionId = "A", synced = true)
        store.markFavourite(artwork("a"), collectionId = "B", synced = true)
        store.removeFromCollection("a", "A")
        store.removeFromCollection("a", "B")
        store.markFavourite(artwork("a"), collectionId = "A", synced = true)
        assertEquals(listOf("B"), ops(FavouriteOutboxEntity.OP_REMOVE).map { it.collectionId })
    }

    @Test fun savingASyncedArtworkIntoASecondCollectionOfflineQueuesTheAdd() = runBlocking {
        store.markFavourite(artwork("a"), collectionId = "A", synced = true)
        store.markFavourite(artwork("a"), collectionId = "B", synced = false)
        assertEquals(listOf("B"), ops(FavouriteOutboxEntity.OP_ADD).map { it.collectionId })
        store.markFavourite(artwork("a"), collectionId = "B", synced = false)
        assertEquals("the same add must not be queued twice", 1, ops(FavouriteOutboxEntity.OP_ADD).size)
    }
}
