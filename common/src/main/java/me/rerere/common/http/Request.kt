package me.rerere.common.http

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import okhttp3.internal.closeQuietly
import okio.IOException
import kotlin.coroutines.resumeWithException

suspend fun Call.await(): Response {
    return suspendCancellableCoroutine { continuation ->
        // 协程被取消时（例如用户点了停止生成）要把这条 HTTP call 一起 cancel 掉。
        // 否则请求会在后台继续跑：响应体没人读、没人关，连接一直占着不放，直到 readTimeout
        // 才释放。连点几次就会把 per-host 的并发名额占满，表现为「停止之后发新消息发不出去」。
        continuation.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) {
                    continuation.resumeWithException(e)
                }
            }

            override fun onResponse(call: Call, response: Response) {
                continuation.resume(response) { cause, _, _ ->
                    response.closeQuietly()
                }
            }
        })
    }
}
