package es.makensi.hdyn.net

import es.makensi.hdyn.BuildConfig
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

object Http {
    /** Generic on purpose: no device, account or personal data ever goes in a header. */
    val USER_AGENT = "HDYN/${BuildConfig.VERSION_NAME} (Android)"

    /**
     * One shared client. No HTTP cache. The User-Agent is added in an *application* interceptor so it is never
     * re-added on redirects (the updater relies on OkHttp dropping Authorization across hosts).
     */
    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .callTimeout(120, TimeUnit.SECONDS) // a backup upload of a few MB on a slow link
            .addInterceptor { chain ->
                chain.proceed(chain.request().newBuilder().header("User-Agent", USER_AGENT).build())
            }
            .build()
    }
}

/** Suspends until the call answers; cancelling the coroutine cancels the call (and closes a late response). */
suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) { if (!cont.isCancelled) cont.resumeWithException(e) }
        override fun onResponse(call: Call, response: Response) { cont.resume(response) { response.close() } }
    })
    cont.invokeOnCancellation { runCatching { cancel() } }
}
