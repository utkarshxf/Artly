package com.orion.templete

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.orion.templete.data.local.AppDatabase
import com.orion.templete.data.local.entity.FavouriteOutboxEntity
import com.orion.templete.data.model.artwork_model.ArtworkDTO
import com.orion.templete.data.repository.FavouriteRemoval
import com.orion.templete.data.repository.FavouritesOfflineStore
import com.orion.templete.data.repository.FavouritesOutboxSync
import com.orion.templete.data.repository.FavouritesRemote
import com.orion.templete.data.repository.RemovalOutcome
import com.orion.templete.data.repository.RemoteResult
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Host-level checks for the outbox sync step and the removal outcomes, against a fake backend. Not device evidence. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class FavouritesOutboxSyncHostTest {
    private lateinit var db: AppDatabase
    private lateinit var store: FavouritesOfflineStore

    private class FakeRemote(val collections: MutableMap<String, MutableSet<String>>) : FavouritesRemote {
        var listFails = false
        var artworksFailFor: String? = null
        var removeResult: RemoteResult<Unit> = RemoteResult.Ok(Unit)
        val removeCalls = mutableListOf<Pair<String, String>>()
        val addCalls = mutableListOf<Pair<String, String>>()
        override suspend fun collectionIds(userId: String): RemoteResult<List<String>> =
            if (listFails) RemoteResult.NoResponse else RemoteResult.Ok(collections.keys.toList())
        override suspend fun artworkIdsIn(collectionId: String): RemoteResult<List<String>> =
            if (artworksFailFor == collectionId) RemoteResult.ServerError else RemoteResult.Ok(collections[collectionId].orEmpty().toList())
        override suspend fun add(collectionId: String, artworkId: String): RemoteResult<Unit> {
            addCalls += collectionId to artworkId; collections.getOrPut(collectionId) { mutableSetOf() }.add(artworkId); return RemoteResult.Ok(Unit)
        }
        override suspend fun remove(collectionId: String, artworkId: String): RemoteResult<Unit> {
            removeCalls += collectionId to artworkId
            if (removeResult is RemoteResult.Ok<*>) collections[collectionId]?.remove(artworkId)
            return removeResult
        }
    }

    @Before fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries().build()
        store = FavouritesOfflineStore(db.favouriteDao())
    }

    @After fun tearDown() = db.close()

    private fun artwork(id: String) = ArtworkDTO(id = id, title = "T$id", artist = "A$id", imageUrl = "https://example.test/$id.jpg", canSave = true, canSetWallpaper = true)

    private suspend fun queuedRemoval(id: String, collection: String) {
        store.markFavourite(artwork(id), collectionId = collection, synced = true)
        store.removeFromCollection(id, collection)
    }

    @Test fun heldInTwoCollectionsRemovesFromOneAndKeepsTheRow() = runBlocking {
        queuedRemoval("a", "A")
        val remote = FakeRemote(mutableMapOf("A" to mutableSetOf("a"), "B" to mutableSetOf("a")))
        assertTrue(!FavouritesOutboxSync(remote, store, "u").run())
        assertEquals(listOf("A" to "a"), remote.removeCalls)
        assertNotNull(db.favouriteDao().getById("a"))
        assertTrue(store.pendingOps().isEmpty())
    }

    @Test fun heldOnlyHereRemovesAndDeletesTheRow() = runBlocking {
        queuedRemoval("a", "A")
        val remote = FakeRemote(mutableMapOf("A" to mutableSetOf("a"), "B" to mutableSetOf()))
        assertTrue(!FavouritesOutboxSync(remote, store, "u").run())
        assertEquals(listOf("A" to "a"), remote.removeCalls)
        assertNull(db.favouriteDao().getById("a"))
    }

    @Test fun alreadyGoneMakesNoRemoveCallAndDeletesTheRow() = runBlocking {
        queuedRemoval("a", "A")
        val remote = FakeRemote(mutableMapOf("A" to mutableSetOf(), "B" to mutableSetOf()))
        assertTrue(!FavouritesOutboxSync(remote, store, "u").run())
        assertTrue(remote.removeCalls.isEmpty())
        assertNull(db.favouriteDao().getById("a"))
    }

    @Test fun aQueuedAddForAnotherCollectionKeepsTheRow() = runBlocking {
        queuedRemoval("a", "A")
        store.markFavourite(artwork("a"), collectionId = "B", synced = false)
        val remote = FakeRemote(mutableMapOf("A" to mutableSetOf("a"), "B" to mutableSetOf()))
        // add runs after the remove is settled here; the row must survive the remove
        FavouritesOutboxSync(remote, store, "u").run()
        assertNotNull(db.favouriteDao().getById("a"))
        assertEquals(listOf("B" to "a"), remote.addCalls)
    }

    @Test fun aFailedLookupOrRemoveKeepsTheOperationAndTheRow() = runBlocking {
        queuedRemoval("a", "A")
        val remote = FakeRemote(mutableMapOf("A" to mutableSetOf("a")))
        remote.listFails = true
        assertTrue(FavouritesOutboxSync(remote, store, "u").run())
        remote.listFails = false
        remote.removeResult = RemoteResult.ServerError
        assertTrue(FavouritesOutboxSync(remote, store, "u").run())
        assertEquals(1, store.pendingOps().size)
        assertEquals(2, store.pendingOps()[0].attempts)
        assertNotNull(db.favouriteDao().getById("a"))
    }

    @Test fun removalOutcomesDecideWhatIsQueued() = runBlocking {
        store.markFavourite(artwork("a"), collectionId = "A", synced = true)
        val remote = FakeRemote(mutableMapOf("A" to mutableSetOf("a")))
        val service = FavouriteRemoval(remote, store)

        remote.removeResult = RemoteResult.ServerError
        assertEquals(RemovalOutcome.REFUSED, service.remove("A", "a"))
        assertTrue("a refused removal must not be queued", store.pendingOps().isEmpty())

        remote.removeResult = RemoteResult.NoResponse
        assertEquals(RemovalOutcome.QUEUED_OFFLINE, service.remove("A", "a"))
        assertEquals(1, store.pendingOps().count { it.op == FavouriteOutboxEntity.OP_REMOVE })

        remote.removeResult = RemoteResult.Ok(Unit)
        assertEquals(RemovalOutcome.REMOVED, service.remove("A", "a"))
        assertEquals("online removal still queues one op for the sync step to settle", 1, store.pendingOps().size)
        assertEquals(listOf("A" to "a", "A" to "a", "A" to "a"), remote.removeCalls)
    }
}
