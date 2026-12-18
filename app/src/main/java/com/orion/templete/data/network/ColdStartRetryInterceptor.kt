package com.orion.templete.data.network

import android.util.Log
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import java.io.IOException

/**
 * The backend runs on Azure's free plan and cold-starts when it has been idle: the first call after
 * a gap can take ~15s and then answer 500, or fail outright with a timeout. The app used to show
 * "Error occurred. Tap to retry." on that first call and wait for a tap.
 *
 * This retries exactly once, after a short pause, when the failure looks like a cold start
 * (5xx, timeout or network error). A second failure is passed through untouched, so a genuinely
 * dead backend still surfaces as an error instead of turning into a retry loop. Only idempotent
 * methods are retried: a POST that timed out may already have been applied server-side.
 */
class ColdStartRetryInterceptor(
    private val waitMillis: Long = 2_000L
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val first: Response = try {
            chain.proceed(request)
        } catch (e: IOException) {
            if (!request.isRetryable()) throw e
            Log.d(TAG, "first call failed (${e.javaClass.simpleName}), retrying once")
            return retry(chain, e)
        }
        if (first.code in 500..599 && request.isRetryable()) {
            Log.d(TAG, "first call returned ${first.code}, retrying once")
            first.close()
            return retry(chain, null)
        }
        return first
    }

    /** One retry. Nothing else is attempted, and the second failure is what the caller sees. */
    private fun retry(chain: Interceptor.Chain, cause: IOException?): Response {
        try {
            Thread.sleep(waitMillis)
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            if (cause != null) throw cause
        }
        return chain.proceed(chain.request())
    }

    private fun Request.isRetryable(): Boolean = method == "GET" || method == "HEAD"

    private companion object {
        const val TAG = "ColdStartRetry"
    }
}
