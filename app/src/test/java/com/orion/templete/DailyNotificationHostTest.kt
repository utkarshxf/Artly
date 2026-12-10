package com.orion.templete

import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.Configuration
import androidx.work.WorkManager
import androidx.work.WorkInfo
import com.orion.templete.work.DailyArtworkNotificationWorker
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Host-level checks for the daily notification. Not device evidence. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DailyNotificationHostTest {

    @Test fun offlineRunStillPostsTheNotificationFromBundledFallback() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        DailyArtworkNotificationWorker.createChannel(ctx)
        val worker = TestListenableWorkerBuilder<DailyArtworkNotificationWorker>(ctx).build()
        val result = worker.doWork()
        assertEquals(ListenableWorker.Result.success(), result)
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val posted = shadowOf(nm).allNotifications
        assertEquals(1, posted.size)
        assertNotNull(posted[0].extras.getCharSequence("android.title"))
    }

    @Test fun schedulingTwiceKeepsOnePeriodicJob() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        WorkManagerTestInitHelper.initializeTestWorkManager(ctx, Configuration.Builder().build())
        DailyArtworkNotificationWorker.schedule(ctx)
        DailyArtworkNotificationWorker.schedule(ctx)
        val infos = WorkManager.getInstance(ctx).getWorkInfosForUniqueWork("daily-artwork-notification").get()
        assertEquals(1, infos.size)
        assertEquals(WorkInfo.State.ENQUEUED, infos[0].state)
    }
}
