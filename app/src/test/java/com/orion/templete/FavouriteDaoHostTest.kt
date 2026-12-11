package com.orion.templete

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.orion.templete.data.local.AppDatabase
import com.orion.templete.data.local.entity.FavouriteEntity
import com.orion.templete.data.local.entity.FavouriteOutboxEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Host-level checks for offline favourites (Room store + outbox). Not device evidence. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class FavouriteDaoHostTest {
    private lateinit var db: AppDatabase

    @Before fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries().build()
    }

    @After fun tearDown() { db.close() }

    private fun fav(id: String, added: Long, sync: String = FavouriteEntity.SYNCED,
                    offline: String = FavouriteEntity.OFFLINE_NONE, bytes: Long = 0) =
        FavouriteEntity(id, "T$id", "A$id", "u$id", null, true, true, added, added, sync, null, bytes, offline)

    @Test fun favouriteIsStoredAndListedNewestFirst() = runBlocking {
        val dao = db.favouriteDao()
        dao.upsert(fav("a", 1)); dao.upsert(fav("b", 2))
        assertEquals(listOf("b", "a"), dao.observeFavourites().first().map { it.artworkId })
    }

    @Test fun pendingRemoveIsHiddenFromTheList() = runBlocking {
        val dao = db.favouriteDao()
        dao.upsert(fav("a", 1)); dao.upsert(fav("b", 2))
        dao.updateSyncState("a", FavouriteEntity.PENDING_REMOVE)
        assertEquals(listOf("b"), dao.observeFavourites().first().map { it.artworkId })
    }

    @Test fun deleteRemovesTheFavourite() = runBlocking {
        val dao = db.favouriteDao()
        dao.upsert(fav("a", 1)); dao.delete("a")
        assertNull(dao.getById("a"))
    }

    @Test fun offlineCopyBytesAreTotalledForReadyOnly() = runBlocking {
        val dao = db.favouriteDao()
        dao.upsert(fav("a", 1)); dao.upsert(fav("b", 2))
        dao.updateOfflineCopy("a", FavouriteEntity.OFFLINE_READY, "/x/a.jpg", 1000)
        dao.updateOfflineCopy("b", FavouriteEntity.OFFLINE_QUEUED, null, 500)
        assertEquals(1000L, dao.totalLocalBytes())
        assertEquals(listOf("a"), dao.readyCopies().map { it.artworkId })
    }

    @Test fun oldestViewedReadyCopyComesFirstForEviction() = runBlocking {
        val dao = db.favouriteDao()
        dao.upsert(fav("a", 1)); dao.upsert(fav("b", 2))
        dao.updateOfflineCopy("a", FavouriteEntity.OFFLINE_READY, "/x/a", 10)
        dao.updateOfflineCopy("b", FavouriteEntity.OFFLINE_READY, "/x/b", 10)
        dao.touch("a", 100); dao.touch("b", 50)
        assertEquals("b", dao.readyOldestFirst().first().artworkId)
    }

    @Test fun outboxKeepsOrderAndCountsAttempts() = runBlocking {
        val dao = db.favouriteDao()
        dao.insertOutbox(FavouriteOutboxEntity(artworkId = "a", op = FavouriteOutboxEntity.OP_ADD, createdAt = 1))
        dao.insertOutbox(FavouriteOutboxEntity(artworkId = "b", op = FavouriteOutboxEntity.OP_REMOVE, createdAt = 2))
        val ops = dao.pendingOps()
        assertEquals(listOf("a", "b"), ops.map { it.artworkId })
        dao.incrementOutboxAttempts(ops[0].id)
        assertEquals(1, dao.pendingOps()[0].attempts)
        dao.deleteOutboxOp(ops[0].id)
        assertEquals(1, dao.pendingOps().size)
        assertNotNull(dao.pendingOps().firstOrNull())
    }
}
