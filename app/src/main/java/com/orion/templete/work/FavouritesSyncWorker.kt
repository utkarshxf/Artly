package com.orion.templete.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.orion.templete.data.local.dao.FavouriteDao
import com.orion.templete.data.local.entity.FavouriteOutboxEntity
import com.orion.templete.data.network.ApiService
import com.orion.templete.data.repository.FavouritesOfflineStore
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit

/**
 * Flushes the favourites outbox to the backend when the network is back.
 * ADD ops replay the save into the collection the user picked. REMOVE ops
 * look up which collection still holds the artwork and call the backend's
 * remove-artwork route, so a removal is not undone by the next sync.
 */
class FavouritesSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Deps {
        fun favouriteDao(): FavouriteDao
        fun favouritesOfflineStore(): FavouritesOfflineStore
        fun apiService(): ApiService
    }

    override suspend fun doWork(): Result {
        val deps = EntryPointAccessors.fromApplication(applicationContext, Deps::class.java)
        val ops = deps.favouritesOfflineStore().pendingOps()
        if (ops.isEmpty()) return Result.success()
        var hadFailure = false
        for (op in ops) {
            try {
                when (op.op) {
                    FavouriteOutboxEntity.OP_ADD -> {
                        val collectionId = op.collectionId
                        if (collectionId == null) {
                            // Cannot route the save; leave the row pending and drop the op
                            deps.favouriteDao().deleteOutboxOp(op.id)
                        } else {
                            val response = deps.apiService().saveOnFavorites(collectionId, op.artworkId)
                            if (response.isSuccessful) {
                                deps.favouritesOfflineStore().confirmSynced(op)
                            } else {
                                deps.favouritesOfflineStore().noteOpFailed(op)
                                hadFailure = true
                            }
                        }
                    }
                    else -> {
                        // REMOVE: find the collection that still holds the artwork and remove it there
                        val userId = com.orion.templete.util.SecureStorage(applicationContext).getUserId()
                        if (userId.isNullOrBlank()) {
                            deps.favouritesOfflineStore().noteOpFailed(op)
                            hadFailure = true
                        } else {
                            val collections = deps.apiService().getFavoritesByUserId(userId)
                            if (!collections.isSuccessful) {
                                deps.favouritesOfflineStore().noteOpFailed(op)
                                hadFailure = true
                            } else {
                                var failed = false
                                for (favorite in collections.body().orEmpty()) {
                                    val favoriteId = favorite.id ?: continue
                                    val artworks = deps.apiService().getArtworkByFavoriteId(favoriteId)
                                    if (!artworks.isSuccessful) {
                                        failed = true
                                        continue
                                    }
                                    // The artwork can sit in more than one collection: clear all of them
                                    if (artworks.body().orEmpty().any { it.id == op.artworkId }) {
                                        val response = deps.apiService().removeArtworkFromFavorites(favoriteId, op.artworkId)
                                        if (!response.isSuccessful) failed = true
                                    }
                                }
                                when {
                                    failed -> {
                                        deps.favouritesOfflineStore().noteOpFailed(op)
                                        hadFailure = true
                                    }
                                    // removed, or already gone from every collection: the local row goes either way
                                    else -> deps.favouritesOfflineStore().confirmSynced(op)
                                }
                            }
                        }
                    }
                }
            } catch (t: Throwable) {
                deps.favouritesOfflineStore().noteOpFailed(op)
                hadFailure = true
            }
        }
        return if (hadFailure) Result.retry() else Result.success()
    }

    companion object {
        private const val UNIQUE_NAME = "favourites-outbox-sync"

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<FavouritesSyncWorker>(1, TimeUnit.HOURS)
                .setConstraints(
                    androidx.work.Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(UNIQUE_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
