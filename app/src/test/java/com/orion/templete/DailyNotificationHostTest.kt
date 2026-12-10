package com.orion.templete

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import com.orion.templete.work.DailyArtworkNotificationWorker
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.Calendar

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

    @Test fun tappingOpensThatArtwork() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        DailyArtworkNotificationWorker.createChannel(ctx)
        val worker = TestListenableWorkerBuilder<DailyArtworkNotificationWorker>(ctx).build()
        worker.doWork()
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val posted = shadowOf(nm).allNotifications
        assertEquals(1, posted.size)
        val intent: Intent = shadowOf(posted[0].contentIntent).savedIntent
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("artistry", intent.data?.scheme)
        assertEquals("artwork", intent.data?.host)
        assertTrue("the artwork id must be carried", !intent.data?.lastPathSegment.isNullOrBlank())
        assertEquals(MainActivity::class.java.name, intent.component?.className)
    }

    @Test fun firstRunIsADayOutNotImmediately() {
        val inAnHour = Calendar.getInstance().apply { add(Calendar.HOUR_OF_DAY, 1) }
        val until = DailyArtworkNotificationWorker.millisUntilNextTarget(inAnHour)
        assertTrue("must be in the future, got $until", until > 0)
        assertTrue("must be within a day, got $until", until <= 24L * 60 * 60 * 1000)

        val atNine = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 9)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        assertEquals(24L * 60 * 60 * 1000, DailyArtworkNotificationWorker.millisUntilNextTarget(atNine))
    }

    @Test fun schedulingTwiceKeepsOneJob() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        WorkManagerTestInitHelper.initializeTestWorkManager(ctx, Configuration.Builder().build())
        DailyArtworkNotificationWorker.schedule(ctx)
        DailyArtworkNotificationWorker.schedule(ctx)
        val infos = WorkManager.getInstance(ctx).getWorkInfosForUniqueWork("daily-artwork-notification").get()
        assertEquals(1, infos.size)
        assertEquals(WorkInfo.State.ENQUEUED, infos[0].state)
    }
}
