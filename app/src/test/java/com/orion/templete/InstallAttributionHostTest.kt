package com.orion.templete

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.orion.templete.util.InstallAttribution
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

/**
 * Host-level checks for install attribution: the parsing, the row we build, and the one POST.
 * Not device evidence - the real install-from-a-tagged-link proof needs an install.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class InstallAttributionHostTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun parsesEncodedReferrer() {
        val raw = "utm_source%3Dpinterest%26utm_medium%3Dsocial%26utm_campaign%3Dpinterest_growth"
        val utm = InstallAttribution.parseReferrer(raw)
        assertEquals("pinterest", utm["utm_source"])
        assertEquals("social", utm["utm_medium"])
        assertEquals("pinterest_growth", utm["utm_campaign"])
    }

    @Test
    fun emptyReferrerIsOrganicNotFailure() {
        assertTrue(InstallAttribution.parseReferrer("").isEmpty())
        assertTrue(InstallAttribution.parseReferrer(null).isEmpty())
        val organic = InstallAttribution.payload("id-1", "", InstallAttribution.STATE_CAPTURED, 1, 2, "2.8.9 (44)", "14", "IN", 3)
        assertEquals("", organic.getString("utmSource"))
        assertEquals("captured", organic.getString("referrerState"))
        val broken = InstallAttribution.payload("id-1", "", InstallAttribution.STATE_UNAVAILABLE, 0, 0, "2.8.9 (44)", "14", "IN", 3)
        assertEquals("unavailable", broken.getString("referrerState"))
        assertTrue("organic and broken must not look the same",
            organic.getString("referrerState") != broken.getString("referrerState"))
    }

    @Test
    fun payloadCarriesTheSourceAndTheRawString() {
        val raw = "utm_source=test_referrer&utm_medium=social"
        val row = InstallAttribution.payload("id-2", raw, InstallAttribution.STATE_CAPTURED, 11, 22, "2.8.9 (44)", "14", "IN", 33)
        assertEquals("test_referrer", row.getString("utmSource"))
        assertEquals(raw, row.getString("referrerRaw"))
        assertEquals(11L, row.getLong("installBeginTs"))
        assertEquals(33L, row.getLong("firstLaunchTs"))
    }

    @Test
    fun postsOnceAndThenStops() {
        server.enqueue(MockResponse().setResponseCode(200).setBody("{\"stored\":true}"))
        val context: Context = ApplicationProvider.getApplicationContext()
        InstallAttribution.init(context)
        InstallAttribution.start(context, server.url("/").toString())

        val first = server.takeRequest(20, TimeUnit.SECONDS)
        assertNotNull("one POST should reach the backend", first)
        val body = JSONObject(first!!.body.readUtf8())
        assertEquals("/install/attribution", first.path)
        assertTrue(body.getString("installId").isNotBlank())
        // No referrer service on the host, so this must be recorded as unavailable, not as organic
        assertEquals("unavailable", body.getString("referrerState"))

        Thread.sleep(500) // let the first response land and the posted flag be written
        InstallAttribution.start(context, server.url("/").toString())
        val second = server.takeRequest(3, TimeUnit.SECONDS)
        assertEquals("a second launch must not post again", null, second)
    }
}
