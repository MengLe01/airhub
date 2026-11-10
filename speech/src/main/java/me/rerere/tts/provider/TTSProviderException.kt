package me.rerere.tts.provider

/**
 * TTS Provider 返回的 HTTP 错误。保留状态码供上层判断是否值得重试。
 *
 * [retryAfterSeconds] 来自服务端 `Retry-After` 响应头（秒）。有限流的 provider 会给这个值，
 * 上层重试时应该尊重它，而不是一律按指数退避硬猜。
 */
class TTSProviderException(
    message: String,
    val statusCode: Int,
    cause: Throwable? = null,
    val retryAfterSeconds: Int? = null,
) : Exception(message, cause) {
    val isRetryable: Boolean
        get() = statusCode == 408 || statusCode == 429 || statusCode in 500..599
}
