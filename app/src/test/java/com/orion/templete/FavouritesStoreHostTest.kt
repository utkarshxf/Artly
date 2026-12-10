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

    @Test fun addThenRemoveBeforeAnySyncLeavesNothingQueued() = runBlocking {
        store.markFavourite(artwork("a"))
        assertEquals(1, store.pendingOps().size)
        store.unmarkFavourite("a")
        assertTrue("nothing should be sent for a save the server never saw", store.pendingOps().isEmpty())
        assertNull(db.favouriteDao().getById("a"))
    }

    @Test fun removingASyncedFavouriteQueuesExactlyOneRemove() = runBlocking {
        store.markFavourite(artwork("a"), synced = true)
        assertTrue(store.pendingOps().isEmpty())
        store.unmarkFavourite("a")
        store.unmarkFavourite("a")
        val ops = store.pendingOps()
        assertEquals(1, ops.size)
        assertEquals(FavouriteOutboxEntity.OP_REMOVE, ops[0].op)
        assertEquals(FavouriteEntity.PENDING_REMOVE, db.favouriteDao().getById("a")?.syncState)
    }

    @Test fun readdingAfterAPendingRemoveCancelsTheRemove() = runBlocking {
        store.markFavourite(artwork("a"), synced = true)
        store.unmarkFavourite("a")
        store.markFavourite(artwork("a"))
        assertTrue("a re-add must not leave a removal queued", store.pendingOps().isEmpty())
        assertEquals(FavouriteEntity.SYNCED, db.favouriteDao().getById("a")?.syncState)
        assertTrue(store.isFavourite("a"))
    }
}
