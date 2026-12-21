package com.orion.templete

import android.app.Application
import android.graphics.Bitmap
import android.os.Build
import android.util.Log
import coil.Coil
import coil.ImageLoader
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import coil.request.CachePolicy
import coil.util.DebugLogger
import com.freshchat.consumer.sdk.Freshchat
import com.freshchat.consumer.sdk.FreshchatConfig
import com.orion.templete.util.TrackEvents
import dagger.hilt.android.HiltAndroidApp
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit


@HiltAndroidApp
class MyApplication: Application() {

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(com.orion.templete.util.CropScreenInsets)

        // Country detection for the geo-ranked feed + default narration language (v2.8.4):
        // cached instantly, refreshed from the backend on every launch.
        com.orion.templete.util.GeoCountry.init(this)

        // Install attribution: read once on first launch, never blocks startup (see InstallAttribution)
        com.orion.templete.util.InstallAttribution.init(this)
        com.orion.templete.util.InstallAttribution.start(this, com.orion.templete.data.network.ApiService.baseurl)
        com.orion.templete.util.GeoCountry.refresh(com.orion.templete.data.network.ApiService.baseurl)

        // Initialize FreshChat
        val freshchatConfig = FreshchatConfig(
            "90f57c79-7961-43bb-9684-a2877adaa8d8",
            "7fd48cef-b81a-4da8-8612-d2c266fa1b9a"
        )
        freshchatConfig.domain = "msdk.in.freshchat.com"
        freshchatConfig.setCameraCaptureEnabled(true)
        freshchatConfig.setGallerySelectionEnabled(true)
        freshchatConfig.setResponseExpectationEnabled(true)
        freshchatConfig.setTeamMemberInfoVisible(true)
        freshchatConfig.setUserEventsTrackingEnabled(true)
        freshchatConfig.setFileSelectionEnabled(true)
        Freshchat.getInstance(applicationContext)?.init(freshchatConfig)

        TrackEvents(this).trackAppOpened()

        // Offline favourites: drop orphaned files and stale READY rows from the store,
        // and keep the periodic outbox sync scheduled
        com.orion.templete.work.FavouritesSyncWorker.schedule(this)

        // Daily artwork notification: channel + periodic worker (fires offline from bundled fallbacks)
        com.orion.templete.work.DailyArtworkNotificationWorker.createChannel(this)
        com.orion.templete.work.DailyArtworkNotificationWorker.schedule(this)
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val deps = dagger.hilt.android.EntryPointAccessors.fromApplication(
                    applicationContext,
                    com.orion.templete.work.FavouriteArtworkDownloadWorker.Deps::class.java
                )
                deps.offlineImageManager().reconcile()
            } catch (t: Throwable) {
                Log.w("OfflineFavourites", "reconcile failed", t)
            }
        }

        // Create custom OkHttpClient that handles both Firebase and Wikimedia
        val okHttpClient = OkHttpClient.Builder()
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val originalRequest = chain.request()
                val originalUrl = originalRequest.url.toString()

                try {
                    Log.d("ImageLoading", "Processing URL: $originalUrl")

                    val requestBuilder = originalRequest.newBuilder()

                    when {
                        // Handle Wikimedia URLs
                        originalUrl.contains("wikimedia.org") -> {
                            Log.d("ImageLoading", "Detected Wikimedia URL")

                            requestBuilder.apply {
                                header("User-Agent", "Artistry/1.0 (Android; ${Build.MODEL}) Coil/2.0")
                                header("Referer", "https://en.wikipedia.org/")
                                header("Accept", "image/webp,image/apng,image/*,*/*;q=0.8")
                                header("Accept-Encoding", "gzip, deflate, br")
                                header("Accept-Language", "en-US,en;q=0.9")
                                header("Cache-Control", "no-cache")
                                header("Pragma", "no-cache")
                            }

                            // Handle URL decoding for Wikimedia
                            val decodedUrl = try {
                                URLDecoder.decode(originalUrl, StandardCharsets.UTF_8.name())
                            } catch (e: Exception) {
                                originalUrl
                            }

                            if (decodedUrl != originalUrl) {
                                Log.d("ImageLoading", "Using decoded URL: $decodedUrl")
                                try {
                                    requestBuilder.url(decodedUrl.toHttpUrl())
                                } catch (e: Exception) {
                                    Log.e("ImageLoading", "Error with decoded URL", e)
                                }
                            }
                        }

                        // Handle Firebase URLs
                        originalUrl.contains("firebasestorage.googleapis.com") -> {
                            Log.d("ImageLoading", "Detected Firebase URL")

                            requestBuilder.apply {
                                header("User-Agent", "Artwrk/1.0 (Android; ${Build.MODEL})")
                                header("Accept", "image/webp,image/apng,image/*,*/*;q=0.8")
                                // Firebase doesn't need special referer headers
                            }
                        }

                        // Handle other URLs with generic headers
                        else -> {
                            Log.d("ImageLoading", "Using generic headers")

                            requestBuilder.apply {
                                header("User-Agent", "Artwrk/1.0 (Android; ${Build.MODEL})")
                                header("Accept", "image/webp,image/apng,image/*,*/*;q=0.8")
                            }
                        }
                    }

                    val newRequest = requestBuilder.build()
                    var response = chain.proceed(newRequest)

                    // Retry logic specifically for Wikimedia 403 errors
                    if (!response.isSuccessful &&
                        originalUrl.contains("wikimedia.org") &&
                        response.code == 403) {

                        response.close()
                        Log.d("ImageLoading", "Retrying Wikimedia with browser User-Agent")

                        val retryRequest = originalRequest.newBuilder()
                            .header("User-Agent", "Mozilla/5.0 (Linux; Android 10; SM-G973F) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/91.0.4472.120 Mobile Safari/537.36")
                            .header("Referer", "https://en.wikipedia.org/")
                            .build()

                        response = chain.proceed(retryRequest)
                    }

                    Log.d("ImageLoading", "Response code: ${response.code}")
                    response

                } catch (e: Exception) {
                    Log.e("ImageLoading", "Error processing URL: $originalUrl", e)

                    // Fallback with generic headers
                    val fallbackRequest = originalRequest.newBuilder()
                        .header("User-Agent", "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36")
                        .build()
                    chain.proceed(fallbackRequest)
                }
            }
            .build()

        // Configure Coil ImageLoader
        val imageLoader = ImageLoader.Builder(this)
            .allowRgb565(false) // High quality
            .bitmapConfig(Bitmap.Config.ARGB_8888)
            .okHttpClient(okHttpClient)
            // Animated stickers in chat: GIF and animated WebP play (Android 9+ decodes both itself; older
            // versions get GIFs only). Still images are not affected.
            .components {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    add(ImageDecoderDecoder.Factory())
                } else {
                    add(GifDecoder.Factory())
                }
            }
            .crossfade(true)
            .respectCacheHeaders(false)
            .memoryCachePolicy(CachePolicy.ENABLED) // Enable memory cache
            .diskCachePolicy(CachePolicy.ENABLED) // Enable disk cache
            .logger(DebugLogger())
            .build()

        Coil.setImageLoader(imageLoader)
    }
}