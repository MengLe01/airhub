package me.rerere.tts.provider.providers

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rerere.common.http.await
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** 音色目录里的一条记录，字段取自 `GET /v1/voices` 的返回。 */
data class BreezeVoiceSummary(
    val id: String,
    val name: String,
    val languageCode: String? = null,
    val description: String? = null,
    /** 该音色是否在账号里被收藏（收藏那一轮拉回来的都置 true）。 */
    val isFavorited: Boolean = false,
    val tags: List<String> = emptyList(),
)

/** `GET /v1/voices` 的一页返回，含翻页所需的信息。 */
data class BreezeVoicePage(
    val voices: List<BreezeVoiceSummary>,
    val hasMore: Boolean,
    val nextPageToken: String?,
)

/**
 * 拉取 Breeze 账号下的音色列表。
 *
 * 音色 ID 形如 `voc_xeh3w54cqvnp`，靠手输几乎不可能记对，设置页需要这个列表让用户点选。
 *
 * 展示策略是写死的「只展示我的 + 收藏」，不给用户筛选选项：
 * - `voice_type=personal` 拉账号下自己配置 / 克隆的音色；
 * - `favorites_only=true` 拉收藏的音色。
 * 两个结果按 `voice_id` 合并去重，来自收藏那一轮的条目标 [BreezeVoiceSummary.isFavorited]。
 *
 * 两轮都要分页拉全（`page_size=100`，用 `next_page_token` 翻页到 `has_more == false`）。
 */
class BreezeVoiceCatalog(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)
        .build(),
) {
    suspend fun list(baseUrl: String, apiKey: String): List<BreezeVoiceSummary> =
        withContext(Dispatchers.IO) {
            require(apiKey.isNotBlank()) { "Breeze TTS API Key is required" }
            val base = baseUrl.trim().trimEnd('/')

            // 先拉「我的」，再拉「收藏」：同一个音色两边都有时保留第一次出现的顺序，
            // 但要把收藏标记补上。
            val merged = LinkedHashMap<String, BreezeVoiceSummary>()
            fetchAllPages(base, apiKey.trim(), voiceType = "personal", favoritesOnly = false)
                .forEach { voice -> if (!merged.containsKey(voice.id)) merged[voice.id] = voice }
            fetchAllPages(base, apiKey.trim(), voiceType = null, favoritesOnly = true)
                .forEach { voice ->
                    val favorited = voice.copy(isFavorited = true)
                    val existing = merged[voice.id]
                    merged[voice.id] = if (existing == null) {
                        favorited
                    } else {
                        // 收藏轮次的信息通常更全（带 tags / description），但语言以第一次为准即可
                        existing.copy(
                            name = existing.name.ifBlank { favorited.name },
                            languageCode = existing.languageCode ?: favorited.languageCode,
                            description = existing.description ?: favorited.description,
                            isFavorited = true,
                            tags = if (favorited.tags.isNotEmpty()) favorited.tags else existing.tags,
                        )
                    }
                }
            merged.values.toList()
        }

    /**
     * 按 `next_page_token` 把某一类音色翻到底。
     * 加页数上限 [MAX_PAGES]：服务端若返回了重复的 token 或死循环的 has_more，不至于把界面卡死。
     */
    private suspend fun fetchAllPages(
        base: String,
        apiKey: String,
        voiceType: String?,
        favoritesOnly: Boolean,
    ): List<BreezeVoiceSummary> {
        val voices = mutableListOf<BreezeVoiceSummary>()
        var nextPageToken: String? = null
        var page = 0
        while (page < MAX_PAGES) {
            val urlBuilder = "$base/v1/voices".toHttpUrlOrNull()
                ?.newBuilder()
                ?: error("Breeze base url is invalid: $base")
            urlBuilder.addQueryParameter("page_size", PAGE_SIZE.toString())
            if (voiceType != null) urlBuilder.addQueryParameter("voice_type", voiceType)
            if (favoritesOnly) urlBuilder.addQueryParameter("favorites_only", "true")
            // 翻页优先用服务端给的 token；第一页或不给 token 时退回页码
            if (nextPageToken != null) {
                urlBuilder.addQueryParameter("next_page_token", nextPageToken)
            } else if (page > 0) {
                urlBuilder.addQueryParameter("page", (page + 1).toString())
            }

            val request = Request.Builder()
                .url(urlBuilder.build())
                .addHeader("xi-api-key", apiKey)
                .get()
                .build()

            // await() 是可取消版本：页面销毁时请求会跟着 cancel，不会留一个线程干等
            val response = httpClient.newCall(request).await()
            response.use {
                if (!it.isSuccessful) {
                    // 错误体可能很长，不往 message 里塞：这条 message 会原样显示在设置页上
                    throw BreezeVoiceCatalogException(
                        statusCode = it.code,
                        message = "Breeze voices request failed (HTTP ${it.code})",
                    )
                }
                val text = it.body.string()
                if (text.isBlank()) break
                val result = parseBreezeVoicePage(text)
                voices.addAll(result.voices)
                if (!result.hasMore) break
                val token = result.nextPageToken
                // has_more 为真却没给 token 时，只能靠页码往后翻；页码也没用了就结束
                if (token.isNullOrBlank() && result.voices.isEmpty()) break
                nextPageToken = token
            }
            page++
        }
        return voices
    }

    private companion object {
        /** 服务端单页上限。 */
        const val PAGE_SIZE = 100

        /** 每类音色最多翻这么多页，防止服务端异常导致死循环。 */
        const val MAX_PAGES = 20
    }
}

/** 音色列表请求失败。只带状态码和一句短提示，详情写日志，不往 UI 上贴响应体。 */
class BreezeVoiceCatalogException(
    val statusCode: Int,
    message: String,
) : Exception(message)

/** 解析 `GET /v1/voices` 的一页返回；脏数据（缺 voice_id 的条目）直接跳过。 */
internal fun parseBreezeVoicePage(json: String): BreezeVoicePage {
    val root = JSONObject(json)
    return BreezeVoicePage(
        voices = parseBreezeVoices(json),
        // 缺省当作没有下一页，避免因为字段缺失而无限翻页
        hasMore = root.optBoolean("has_more", false),
        nextPageToken = root.optString("next_page_token").takeIf { it.isNotBlank() },
    )
}

/** 解析 `voices` 数组；字段缺失时做合理回落，脏条目跳过。 */
internal fun parseBreezeVoices(json: String): List<BreezeVoiceSummary> {
    val array = JSONObject(json).optJSONArray("voices") ?: return emptyList()
    return buildList {
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val id = item.optString("voice_id")
            if (id.isBlank()) continue
            add(
                BreezeVoiceSummary(
                    id = id,
                    name = item.optString("name").ifBlank { id },
                    languageCode = item.optString("language_code").takeIf { it.isNotBlank() },
                    description = item.optString("description").takeIf { it.isNotBlank() },
                    isFavorited = item.optBoolean("is_favorited", false),
                    tags = parseTags(item),
                )
            )
        }
    }
}

/** `tags` 可能是字符串数组，也可能压根不存在；不是数组就当空列表。 */
private fun parseTags(item: JSONObject): List<String> {
    val array = item.optJSONArray("tags") ?: return emptyList()
    return buildList {
        for (index in 0 until array.length()) {
            val tag = array.optString(index)
            if (tag.isNotBlank()) add(tag)
        }
    }
}
