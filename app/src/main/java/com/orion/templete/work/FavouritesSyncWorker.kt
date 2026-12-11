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
import com.orion.templete.data.repository.ApiFavouritesRemote
import com.orion.templete.data.repository.FavouritesOfflineStore
import com.orion.templete.data.repository.FavouritesOutboxSync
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
        if (deps.favouritesOfflineStore().pendingOps().isEmpty()) return Result.success()
        val userId = com.orion.templete.util.SecureStorage(applicationContext).getUserId()
        val failed = FavouritesOutboxSync(ApiFavouritesRemote(deps.apiService()), deps.favouritesOfflineStore(), userId).run()
        return if (failed) Result.retry() else Result.success()
    }

    companion object {
        private const val UNIQUE_NAME = "favourites-outbox-sync"

        /** Starts a sync as soon as there is a connection, so a removal does not wait for the hourly run. */
        fun syncNow(context: Context) {
            val request = androidx.work.OneTimeWorkRequestBuilder<FavouritesSyncWorker>()
                .setConstraints(
                    androidx.work.Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
                )
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork("favourites-outbox-sync-now", androidx.work.ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }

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
