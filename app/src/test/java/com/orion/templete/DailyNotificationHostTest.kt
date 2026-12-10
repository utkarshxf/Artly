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
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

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

    private fun at(hour: Int, minute: Int) = Calendar.getInstance(TimeZone.getTimeZone("Asia/Kolkata"), Locale.US).apply {
        clear()
        set(2026, Calendar.JANUARY, 15, hour, minute, 0)
    }

    @Test fun theFirstRunLandsOnTheNineAmSlot() {
        val hour = 60L * 60 * 1000
        // A function that always returned 24h would pass a loose range check, so pin exact values
        assertEquals(22 * hour + 30 * 60 * 1000, DailyArtworkNotificationWorker.millisUntilNextTarget(at(10, 30)))
        assertEquals(1 * hour, DailyArtworkNotificationWorker.millisUntilNextTarget(at(8, 0)))
        assertEquals(30 * 60 * 1000, DailyArtworkNotificationWorker.millisUntilNextTarget(at(8, 30)))
        assertEquals(24 * hour, DailyArtworkNotificationWorker.millisUntilNextTarget(at(9, 0)))
        assertEquals(TimeUnit.HOURS.toMillis(24) - TimeUnit.MINUTES.toMillis(1),
            DailyArtworkNotificationWorker.millisUntilNextTarget(at(9, 1)))
    }

    @Test fun everyBundledFallbackEntryCarriesAnArtworkId() {
        // A tap can only open the right artwork if every offline entry has an id
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val json = ctx.assets.open("daily_artworks.json").bufferedReader().use { it.readText() }
        val array = org.json.JSONArray(json)
        assertTrue("the bundled fallback list is empty", array.length() > 0)
        for (i in 0 until array.length()) {
            val id = array.getJSONObject(i).optString("id")
            assertTrue("fallback entry " + i + " has no id", id.isNotBlank())
        }
    }

    @Test fun schedulingTwiceKeepsTheSameJob() {
        // schedule() runs from Application.onCreate, including the process start WorkManager makes
        // to run the job itself, so a second call must not replace the queued work
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        WorkManagerTestInitHelper.initializeTestWorkManager(ctx, Configuration.Builder().build())
        DailyArtworkNotificationWorker.schedule(ctx)
        val first = WorkManager.getInstance(ctx).getWorkInfosForUniqueWork("daily-artwork-notification").get().single().id
        DailyArtworkNotificationWorker.schedule(ctx)
        val infos = WorkManager.getInstance(ctx).getWorkInfosForUniqueWork("daily-artwork-notification").get()
        assertEquals(1, infos.size)
        assertEquals(WorkInfo.State.ENQUEUED, infos[0].state)
        assertEquals("the second call must keep the queued work, not replace it", first, infos[0].id)
        assertEquals(
            "the update migration must run once only",
            2,
            ctx.getSharedPreferences("daily_artwork", Context.MODE_PRIVATE).getInt("schedule_version", 0)
        )
    }
}
