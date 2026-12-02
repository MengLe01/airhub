package me.rerere.rikkahub.data.ai.transformers

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import me.rerere.common.cache.FileLruCache
import java.io.File
import java.security.MessageDigest

private const val TAG = "OcrCache"

/** 缓存目录。 */
private const val CACHE_DIR = "ocr"

/** 条目数上限：单条只有几 KB，主要靠条数控制。 */
private const val MAX_CACHE_ENTRIES = 256

/** 总大小上限，兜底用；正常情况远达不到。 */
private const val MAX_CACHE_BYTES = 8L * 1024 * 1024

private const val TEMP_SUFFIX = ".tmp"

private const val HEX_DIGITS = "0123456789abcdef"

/**
 * OCR 结果的磁盘缓存（`cacheDir/ocr/<key>.json`）。
 *
 * **键 = SHA-256(相对路径 | 文件大小 | OCR 模型 ID)**，不含修改时间：
 * 备份恢复会把原图重新写一遍，mtime 变成恢复时刻，含 mtime 的键就全部对不上了。
 * 而 [me.rerere.rikkahub.data.files.FilesManager] 生成的是 UUID 文件名，
 * 同一个相对路径永远指向同一份内容，去掉 mtime 是安全的；保留 size 作为额外校验。
 *
 * 键里也不含绝对路径，换设备后相对路径不变，缓存才能跟着备份走
 * （虽然当前备份还不打包缓存，但这个性质以后要用）。
 *
 * 条目里存 `promptHash` 而不是把它放进键：同一张图改 prompt 会**覆盖同一条**，
 * 不会因为试了几个 prompt 就留下好几份重复结果。
 */
class OcrCache(context: Context) {

    private val directory = File(context.applicationContext.cacheDir, CACHE_DIR)

    private val lru = FileLruCache(
        directory = directory,
        maxBytes = MAX_CACHE_BYTES,
        maxEntries = MAX_CACHE_ENTRIES,
    )

    /**
     * 取一条缓存。键相同但 prompt 变了的条目算未命中，同时删掉它避免占位。
     */
    suspend fun get(key: String, promptHash: String): OcrCacheEntry? = withContext(Dispatchers.IO) {
        val file = fileFor(key)
        if (!file.isFile) return@withContext null

        val entry = runCatching {
            json.decodeFromString(OcrCacheEntry.serializer(), file.readText())
        }.getOrNull()

        if (entry == null) {
            // 损坏的条目不能留，否则每次都会读到同一份坏数据
            Log.w(TAG, "drop corrupted cache entry: $key")
            file.delete()
            return@withContext null
        }
        if (entry.promptHash != promptHash) {
            // prompt 变了，旧结果的语义已经不对；删掉让调用方重跑并覆盖
            Log.i(TAG, "prompt changed, invalidating $key")
            file.delete()
            return@withContext null
        }
        lru.touch(file)
        entry
    }

    /** 写一条缓存；同一张图换 prompt 会覆盖旧条目。 */
    suspend fun put(
        key: String,
        relativePath: String,
        text: String,
        modelId: String,
        promptHash: String,
    ) {
        withContext(Dispatchers.IO) {
            val entry = OcrCacheEntry(
                relativePath = relativePath,
                text = text,
                modelId = modelId,
                promptHash = promptHash,
                createdAt = System.currentTimeMillis(),
            )
            val written = runCatching {
                directory.mkdirs()
                val target = fileFor(key)
                val temp = File(directory, target.name + TEMP_SUFFIX)
                temp.writeText(json.encodeToString(OcrCacheEntry.serializer(), entry))
                if (temp.renameTo(target)) {
                    true
                } else {
                    temp.delete()
                    false
                }
            }.getOrDefault(false)

            if (!written) {
                Log.w(TAG, "write cache entry failed: $key")
                return@withContext
            }
            lru.evictIfNeeded()
        }
    }

    /** 供管理页：列出全部条目。只 stat + 读 JSON，不碰原图。 */
    suspend fun listEntries(): List<OcrCacheListItem> = withContext(Dispatchers.IO) {
        lru.list()
            .filter { it.file.name.endsWith(".json") }
            .mapNotNull { info ->
                val entry = runCatching {
                    json.decodeFromString(OcrCacheEntry.serializer(), info.file.readText())
                }.getOrNull() ?: return@mapNotNull null
                OcrCacheListItem(
                    key = info.key,
                    entry = entry,
                    sizeBytes = info.size,
                    lastUsed = info.lastUsed,
                )
            }
            .sortedByDescending { it.lastUsed }
    }

    /** 删除一条缓存。 */
    suspend fun remove(key: String): Boolean = withContext(Dispatchers.IO) {
        fileFor(key).delete()
    }

    /** 清空整个缓存。 */
    suspend fun clear() {
        lru.clear()
    }

    private fun fileFor(key: String): File = File(directory, "$key.json")

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        /** 键：相对路径 + 文件大小 + OCR 模型。刻意不含 mtime 与绝对路径。 */
        fun cacheKeyFor(relativePath: String, sizeBytes: Long, modelId: String): String {
            val payload = "$relativePath\u0000$sizeBytes\u0000$modelId"
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(payload.toByteArray(Charsets.UTF_8))
            return buildString(digest.size * 2) {
                digest.forEach { byte ->
                    val value = byte.toInt() and 0xFF
                    append(HEX_DIGITS[value ushr 4])
                    append(HEX_DIGITS[value and 0x0F])
                }
            }
        }

        /** prompt 的哈希，取前 16 位十六进制足够区分。 */
        fun promptHashOf(prompt: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(prompt.toByteArray(Charsets.UTF_8))
            return buildString(16) {
                for (i in 0 until 8) {
                    val value = digest[i].toInt() and 0xFF
                    append(HEX_DIGITS[value ushr 4])
                    append(HEX_DIGITS[value and 0x0F])
                }
            }
        }
    }
}

/** `<key>.json` 的内容。 */
@Serializable
data class OcrCacheEntry(
    /** 相对 `filesDir` 的路径，不含绝对路径，换设备也有效。 */
    val relativePath: String,
    val text: String,
    val modelId: String,
    val promptHash: String,
    val createdAt: Long = 0L,
)

/** 管理页列表项。 */
data class OcrCacheListItem(
    val key: String,
    val entry: OcrCacheEntry,
    val sizeBytes: Long,
    val lastUsed: Long,
)
