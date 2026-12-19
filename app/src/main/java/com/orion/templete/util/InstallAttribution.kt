package com.orion.templete.util

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import com.android.installreferrer.api.InstallReferrerClient
import com.android.installreferrer.api.InstallReferrerClient.InstallReferrerResponse
import com.android.installreferrer.api.InstallReferrerStateListener
import com.android.installreferrer.api.ReferrerDetails
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.URLDecoder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Play Install Referrer, read once on first launch and posted once to the backend.
 *
 * Two things this deliberately does NOT do: it never blocks or crashes startup, and it never
 * treats a failed read as "no attribution". An empty referrer is a real answer - the organic
 * bucket, which is where Play-browse installs land - and it is recorded as [STATE_EMPTY].
 * A read that could not be made is [STATE_UNAVAILABLE], so "no attribution" and "attribution
 * broken" are never the same row.
 */
object InstallAttribution {

    private const val TAG = "InstallAttribution"
    private const val PREFS = "install_attribution_prefs"
    private const val KEY_INSTALL_ID = "install_id"
    private const val KEY_CAPTURED = "referrer_captured"
    private const val KEY_POSTED = "posted"
    private const val KEY_RAW = "referrer_raw"
    private const val KEY_STATE = "referrer_state"
    private const val KEY_SOURCE = "utm_source"

    /** The API answered. The string may be empty, which is the organic bucket. */
    const val STATE_CAPTURED = "captured"
    /** The API could not be reached or is unsupported. Not an attribution answer. */
    const val STATE_UNAVAILABLE = "unavailable"

    private var prefs: android.content.SharedPreferences? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .build()

    fun init(context: Context) {
        if (prefs == null) {
            prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        }
    }

    /** Parses a raw referrer string. Pure, so it is testable without a device. */
    fun parseReferrer(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        // Play hands us the utm string URL-encoded as a whole ("utm_source%3Dx%26..."),
        // so decode the whole thing before splitting it into pairs.
        val decoded = decode(raw)
        decoded.split('&').forEach { pair ->
            if (pair.isBlank()) return@forEach
            val idx = pair.indexOf('=')
            if (idx <= 0) return@forEach
            val key = pair.substring(0, idx).trim()
            val value = pair.substring(idx + 1).trim()
            if (key.isNotEmpty() && !out.containsKey(key)) out[key] = value
        }
        return out
    }

    private fun decode(value: String): String = try {
        URLDecoder.decode(value, "UTF-8")
    } catch (e: Exception) {
        value
    }

    /** The row we would post for a captured referrer. Pure, so it is testable. */
    fun payload(
        installId: String,
        raw: String,
        state: String,
        installBeginTs: Long,
        referrerClickTs: Long,
        appVersion: String,
        androidVersion: String,
        country: String,
        firstLaunchTs: Long
    ): JSONObject {
        val utm = parseReferrer(raw)
        return JSONObject().apply {
            put("installId", installId)
            put("referrerRaw", raw)
            put("referrerState", state)
            put("utmSource", utm["utm_source"] ?: "")
            put("utmMedium", utm["utm_medium"] ?: "")
            put("utmCampaign", utm["utm_campaign"] ?: "")
            put("utmContent", utm["utm_content"] ?: "")
            put("utmTerm", utm["utm_term"] ?: "")
            put("installBeginTs", installBeginTs)
            put("referrerClickTs", referrerClickTs)
            put("appVersion", appVersion)
            put("androidVersion", androidVersion)
            put("country", country)
            put("firstLaunchTs", firstLaunchTs)
        }
    }

    fun installId(context: Context): String {
        init(context)
        val p = prefs ?: return UUID.randomUUID().toString()
        p.getString(KEY_INSTALL_ID, null)?.let { return it }
        val id = UUID.randomUUID().toString()
        p.edit().putString(KEY_INSTALL_ID, id).apply()
        return id
    }

    fun cachedReferrer(): String? = prefs?.getString(KEY_RAW, null)
    fun cachedState(): String? = prefs?.getString(KEY_STATE, null)
    fun cachedSource(): String? = prefs?.getString(KEY_SOURCE, null)

    /** Called from Application.onCreate. Returns immediately; all work happens off the main thread. */
    fun start(context: Context, baseUrl: String) {
        init(context)
        val app = context.applicationContext
        val p = prefs ?: return
        if (p.getBoolean(KEY_POSTED, false)) return
        scope.launch {
            try {
                if (!p.getBoolean(KEY_CAPTURED, false)) {
                    capture(app)
                }
                if (p.getBoolean(KEY_CAPTURED, false)) {
                    post(app, baseUrl)
                }
            } catch (e: Throwable) {
                Log.d(TAG, "attribution skipped: ${e.javaClass.simpleName}")
            }
        }
    }

    private fun capture(context: Context) {
        val p = prefs ?: return
        var raw = ""
        var state = STATE_UNAVAILABLE
        var beginTs = 0L
        var clickTs = 0L
        var referrerClient: InstallReferrerClient? = null
        try {
            referrerClient = InstallReferrerClient.newBuilder(context).build()
            referrerClient.startConnection(object : InstallReferrerStateListener {
                override fun onInstallReferrerSetupFinished(responseCode: Int) {
                    try {
                        when (responseCode) {
                            InstallReferrerResponse.OK -> {
                                val details: ReferrerDetails = referrerClient!!.installReferrer
                                raw = details.installReferrer ?: ""
                                beginTs = details.installBeginTimestampSeconds
                                clickTs = details.referrerClickTimestampSeconds
                                state = STATE_CAPTURED
                            }
                            InstallReferrerResponse.FEATURE_NOT_SUPPORTED -> state = STATE_UNAVAILABLE
                            InstallReferrerResponse.SERVICE_UNAVAILABLE -> state = STATE_UNAVAILABLE
                            else -> state = STATE_UNAVAILABLE
                        }
                    } catch (e: Throwable) {
                        state = STATE_UNAVAILABLE
                    } finally {
                        try { referrerClient?.endConnection() } catch (e: Throwable) { /* nothing to do */ }
                        persist(context, raw, state, beginTs, clickTs)
                    }
                }

                override fun onInstallReferrerServiceDisconnected() {
                    // Leave it uncaptured; the next launch tries again.
                    Log.d(TAG, "referrer service disconnected")
                }
            })
        } catch (e: Throwable) {
            Log.d(TAG, "referrer read failed: ${e.javaClass.simpleName}")
            persist(context, "", STATE_UNAVAILABLE, 0L, 0L)
        }
    }

    private fun persist(context: Context, raw: String, state: String, beginTs: Long, clickTs: Long) {
        val p = prefs ?: return
        val utm = parseReferrer(raw)
        p.edit()
            .putBoolean(KEY_CAPTURED, true)
            .putString(KEY_RAW, raw)
            .putString(KEY_STATE, state)
            .putString(KEY_SOURCE, utm["utm_source"] ?: "")
            .putLong("install_begin_ts", beginTs)
            .putLong("referrer_click_ts", clickTs)
            .putLong("first_launch_ts", System.currentTimeMillis() / 1000)
            .apply()
        Log.d(TAG, "referrer state=$state source=${utm["utm_source"] ?: ""}")
    }

    private fun post(context: Context, baseUrl: String) {
        val p = prefs ?: return
        val installId = installId(context)
        val body = payload(
            installId = installId,
            raw = p.getString(KEY_RAW, "") ?: "",
            state = p.getString(KEY_STATE, STATE_UNAVAILABLE) ?: STATE_UNAVAILABLE,
            installBeginTs = p.getLong("install_begin_ts", 0L),
            referrerClickTs = p.getLong("referrer_click_ts", 0L),
            appVersion = appVersion(context),
            androidVersion = Build.VERSION.RELEASE ?: "",
            country = Locale.getDefault().country ?: "",
            firstLaunchTs = p.getLong("first_launch_ts", System.currentTimeMillis() / 1000)
        )
        val request = Request.Builder()
            .url(baseUrl.trimEnd('/') + "/install/attribution")
            .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        try {
            client.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    p.edit().putBoolean(KEY_POSTED, true).apply()
                } else {
                    Log.d(TAG, "attribution post refused: ${response.code}")
                }
            }
        } catch (e: Exception) {
            Log.d(TAG, "attribution post failed: ${e.javaClass.simpleName}")
        }
    }

    private fun appVersion(context: Context): String = try {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        "${info.versionName} (${if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()})"
    } catch (e: PackageManager.NameNotFoundException) {
        ""
    }
}
