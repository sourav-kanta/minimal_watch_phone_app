package com.example.mw_watch_companion.common

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class HttpResult(
    val code: Int,
    val body: String?
) {
    val isSuccessful: Boolean get() = code in 200..299
}

object AppHttpClient {
    private const val DEFAULT_CONNECT_TIMEOUT_MS = 10_000L
    private const val DEFAULT_READ_TIMEOUT_MS = 15_000L
    private const val DEFAULT_WRITE_TIMEOUT_MS = 10_000L

    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(DEFAULT_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(DEFAULT_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .writeTimeout(DEFAULT_WRITE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .build()

    suspend fun execute(
        request: Request,
        connectTimeoutMs: Long? = null,
        readTimeoutMs: Long? = null
    ): HttpResult {
        val effectiveClient = if (connectTimeoutMs == null && readTimeoutMs == null) {
            client
        } else {
            client.newBuilder().apply {
                connectTimeoutMs?.let { connectTimeout(it, TimeUnit.MILLISECONDS) }
                readTimeoutMs?.let { readTimeout(it, TimeUnit.MILLISECONDS) }
            }.build()
        }

        val call = effectiveClient.newCall(request)
        return suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation {
                runCatching { call.cancel() }
            }

            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) {
                        continuation.resumeWithException(e)
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use { resp ->
                        val text = try {
                            resp.body?.string()
                        } catch (e: IOException) {
                            if (continuation.isActive) {
                                continuation.resumeWithException(e)
                            }
                            return
                        }
                        if (continuation.isActive) {
                            continuation.resume(HttpResult(resp.code, text))
                        }
                    }
                }
            })
        }
    }
}
