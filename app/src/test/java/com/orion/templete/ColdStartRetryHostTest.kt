package com.orion.templete

import com.orion.templete.data.network.ColdStartRetryInterceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Host-level checks for the cold-start retry: one retry, never two, and never on a POST.
 * Not device evidence - the on-device cold start is confirmed separately, on a real device.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ColdStartRetryHostTest {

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

    private fun client(waitMillis: Long = 0L): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor(ColdStartRetryInterceptor(waitMillis = waitMillis))
            .build()

    private fun get(c: OkHttpClient) =
        c.newCall(Request.Builder().url(server.url("/genres/all")).build())

    @Test
    fun fiveHundredThenSuccess_retriesOnce_waits_thenReturnsContent() {
        server.enqueue(MockResponse().setResponseCode(500).setBody("{\"error\":\"cold\"}"))
        server.enqueue(MockResponse().setResponseCode(200).setBody("[{\"name\":\"Other\"}]"))

        val started = System.currentTimeMillis()
        val response = get(client(waitMillis = 150L)).execute()
        val elapsed = System.currentTimeMillis() - started

        assertEquals(200, response.code)
        assertEquals("[{\"name\":\"Other\"}]", response.body?.string())
        assertEquals("one retry means exactly two requests", 2, server.requestCount)
        assertTrue("the retry waits before it fires (waited ${elapsed}ms)", elapsed >= 150L)
    }

    @Test
    fun fiveHundredTwice_surfacesTheError_andDoesNotLoop() {
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setResponseCode(200).setBody("[]"))

        val response = get(client()).execute()

        assertEquals("second failure reaches the caller unchanged", 500, response.code)
        assertEquals("no third attempt", 2, server.requestCount)
    }

    @Test
    fun networkErrorThenSuccess_retriesOnce() {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        server.enqueue(MockResponse().setResponseCode(200).setBody("[]"))

        val response = get(client()).execute()

        assertEquals(200, response.code)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun postIsNeverRetried() {
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))

        val request = Request.Builder()
            .url(server.url("/admin/artists/x/artworks"))
            .post("{}".toRequestBody())
            .build()
        val response = client().newCall(request).execute()

        assertEquals("a POST that may have been applied is not replayed", 500, response.code)
        assertEquals(1, server.requestCount)
    }
}
