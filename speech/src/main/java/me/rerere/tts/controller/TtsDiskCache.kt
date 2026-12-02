package me.rerere.tts.controller

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import me.rerere.common.cache.FileLruCache
import me.rerere.tts.model.AudioFormat
import me.rerere.tts.model.TTSResponse
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest

private const val TAG = "TtsDiskCache"

/** 磁盘缓存总大小上限。 */
private const val MAX_CACHE_BYTES = 128L * 1024 * 1024

/** 条目数上限，防止大量小条目拖慢目录遍历。 */
private const val MAX_CACHE_ENTRIES = 512

/** 尚未 rename 生效的临时文件后缀。 */
private const val TEMP_SUFFIX = ".tmp"

private const val HEX_DIGITS = "0123456789abcdef"

/** 元数据文件名后缀；音频文件用真实格式后缀，见 [audioExtension]。 */
private const val META_SUFFIX = ".json"

/**
 * 合成音频的磁盘缓存（`context.cacheDir/tts/`）。
 *
 * 一条缓存由**两个文件**组成，同基名：
 * - `<key>.mp3` / `<key>.wav` / `<key>.ogg` / `<key>.aac` / `<key>.opus` —— 纯音频，
 *   后缀是真实格式，导出去任何播放器都能直接打开；
 * - `<key>.json` —— 分片文本、供应商指纹、格式、时长等元数据。
 *
 * 拆成两个文件是为了让音频保持「纯音频」形态（可试听、可导出、可分享），
 * 元数据留在旁边供管理页显示「这段音频对应的文字」。
 *
 * PCM 会在写入前补上 WAV 头：裸 PCM 没有文件头，离开本程序就无法播放。
 * 补头只是加 44 字节，不重新编码。
 *
 * 必须两个文件都在才算一条有效缓存；只有其中一个的属于「写到一半进程被杀」的残留，
 * 由 [removeOrphans] 清掉。
 */
class TtsDiskCache(context: Context) {
    private val directory = File(context.applicationContext.cacheDir, "tts")

    private val lru = FileLruCache(
        directory = directory,
        maxBytes = MAX_CACHE_BYTES,
        maxEntries = MAX_CACHE_ENTRIES,
    )

    /** 读一条缓存；音频或元数据缺失、损坏都返回 null。命中时刷新最近使用时间。 */
    suspend fun get(key: String): TTSResponse? = withContext(Dispatchers.IO) {
        if (!isValidKey(key)) return@withContext null
        val meta = readMeta(key) ?: return@withContext null
        val audio = File(directory, key + audioExtension(meta.format))
        if (!audio.isFile) return@withContext null

        val bytes = runCatching { audio.readBytes() }.getOrNull()
        if (bytes == null || bytes.isEmpty()) {
            Log.w(TAG, "drop unreadable cache entry: $key")
            remove(key)
            return@withContext null
        }
        // 音频和元数据都命中才算真的用过，两个文件一起刷新
        lru.touch(audio)
        lru.touch(File(directory, key + META_SUFFIX))
        TTSResponse(
            audioData = bytes,
            format = meta.format,
            sampleRate = meta.sampleRate,
            duration = meta.durationSeconds,
        )
    }

    /** 写一条缓存；写失败就放弃这次缓存，不影响调用方。写完后顺手做淘汰。 */
    suspend fun put(key: String, text: String, response: TTSResponse) {
        withContext(Dispatchers.IO) {
            if (!isValidKey(key)) return@withContext
            val stored = if (response.format == AudioFormat.PCM) {
                // 裸 PCM 没有头部，落盘后除了本程序没人能播；补一个 WAV 头
                response.copy(
                    audioData = PcmWave.pcmToWav(response.audioData, response.sampleRate ?: 24000),
                    format = AudioFormat.WAV,
                )
            } else {
                response
            }

            val written = runCatching {
                directory.mkdirs()
                writeAtomically(
                    File(directory, key + audioExtension(stored.format)),
                    stored.audioData,
                ) && writeAtomically(
                    File(directory, key + META_SUFFIX),
                    json.encodeToString(
                        TtsCacheMeta.serializer(),
                        TtsCacheMeta(
                            text = text,
                            format = stored.format,
                            sampleRate = stored.sampleRate,
                            durationSeconds = stored.duration,
                            createdAt = System.currentTimeMillis(),
                        ),
                    ).toByteArray(Charsets.UTF_8),
                )
            }.getOrDefault(false)

            if (!written) {
                Log.w(TAG, "write cache entry failed: $key")
                remove(key)
                return@withContext
            }
            lru.evictIfNeeded()
        }
    }

    /** 删除一条缓存（音频 + 元数据）。 */
    suspend fun remove(key: String) = withContext(Dispatchers.IO) {
        if (!isValidKey(key)) return@withContext
        val meta = readMeta(key)
        val audio = meta?.let { File(directory, key + audioExtension(it.format)) }
        audio?.delete()
        File(directory, key + META_SUFFIX).delete()
        Unit
    }

    /** 清空整个磁盘缓存。 */
    suspend fun clear() {
        lru.clear()
    }

    /** 清理「写到一半」留下的残留：同基名必须同时有音频和元数据。 */
    suspend fun removeOrphans(): Int = withContext(Dispatchers.IO) {
        // 音频后缀有五种，无法用「固定必需后缀」表达，所以这里自己按组判断：
        // 组里同时有 .json 和至少一个已知音频后缀才算完整。
        runCatching {
            var removed = 0
            lru.list().groupBy { it.key }.forEach { (key, infos) ->
                val names = infos.map { it.file.name }.toSet()
                val hasMeta = (key + META_SUFFIX) in names
                val hasAudio = AudioFormat.entries.any { (key + audioExtension(it)) in names }
                if (hasMeta && hasAudio) return@forEach
                infos.forEach { info ->
                    if (info.file.delete()) removed++
                }
            }
            if (removed > 0) Log.i(TAG, "removed $removed orphan file(s)")
            removed
        }.onFailure { Log.w(TAG, "removeOrphans failed", it) }
            .getOrDefault(0)
    }

    /** 供管理页：列出全部有效条目。 */
    suspend fun listEntries(): List<TtsCacheEntry> = withContext(Dispatchers.IO) {
        lru.list()
            .filter { it.file.name.endsWith(META_SUFFIX) }
            .mapNotNull { info ->
                val key = info.key
                val meta = readMeta(key) ?: return@mapNotNull null
                val audio = File(directory, key + audioExtension(meta.format))
                if (!audio.isFile) return@mapNotNull null
                TtsCacheEntry(
                    key = key,
                    text = meta.text,
                    audioFile = audio,
                    durationMs = (meta.durationSeconds ?: 0f).let { (it * 1000).toLong() },
                    sizeBytes = info.size + audio.length(),
                    lastUsed = maxOf(info.lastUsed, audio.lastModified()),
                )
            }
            .sortedByDescending { it.lastUsed }
    }

    private fun readMeta(key: String): TtsCacheMeta? {
        val file = File(directory, key + META_SUFFIX)
        if (!file.isFile) return null
        return runCatching {
            json.decodeFromString(TtsCacheMeta.serializer(), file.readText())
        }.getOrNull()
    }

    private fun writeAtomically(target: File, bytes: ByteArray): Boolean {
        val temp = File(target.parentFile, target.name + TEMP_SUFFIX)
        return runCatching {
            temp.writeBytes(bytes)
            if (temp.renameTo(target)) {
                true
            } else {
                temp.delete()
                false
            }
        }.getOrDefault(false)
    }

    /** 只接受 64 位小写十六进制，避免 key 被当成相对路径写到缓存目录外面。 */
    private fun isValidKey(key: String): Boolean =
        key.length == 64 && key.all { it in '0'..'9' || it in 'a'..'f' }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        /**
         * 「供应商指纹 + 分片文本」→ 磁盘缓存键（SHA-256 十六进制，64 字符）。
         *
         * payload 与 [TtsController] 里 `stableChunkId` 的完全一致（指纹 + `\u0000` + 文本长度 +
         * `\u0000` + 文本），这样内存缓存和磁盘缓存天然对齐；纯函数，方便单测。
         */
        fun cacheKeyFor(fingerprint: String, text: String): String {
            val payload = buildString {
                append(fingerprint)
                append('\u0000')
                append(text.length)
                append('\u0000')
                append(text)
            }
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

        /** 每种格式的落盘后缀；WAV 也覆盖 PCM（写入前已补头）。 */
        internal fun audioExtension(format: AudioFormat): String = when (format) {
            AudioFormat.MP3 -> ".mp3"
            AudioFormat.WAV -> ".wav"
            AudioFormat.OGG -> ".ogg"
            AudioFormat.AAC -> ".aac"
            AudioFormat.OPUS -> ".opus"
            AudioFormat.PCM -> ".wav"
        }
    }
}

/** 一条磁盘缓存的完整信息，供管理页展示。 */
data class TtsCacheEntry(
    val key: String,
    val text: String,
    val audioFile: File,
    val durationMs: Long,
    val sizeBytes: Long,
    val lastUsed: Long,
)

/** `<key>.json` 的内容。 */
@Serializable
internal data class TtsCacheMeta(
    val text: String,
    val format: AudioFormat,
    val sampleRate: Int? = null,
    val durationSeconds: Float? = null,
    val createdAt: Long = 0L,
)

/** 裸 PCM 补 WAV 头。与 AudioPlayer 里那份逻辑一致，抽出来供缓存落盘使用。 */
internal object PcmWave {
    fun pcmToWav(
        pcm: ByteArray,
        sampleRate: Int,
        channels: Int = 1,
        bitsPerSample: Int = 16,
    ): ByteArray {
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val out = ByteArrayOutputStream()
        with(out) {
            write("RIFF".toByteArray())
            write(intToBytes(36 + pcm.size))
            write("WAVE".toByteArray())
            write("fmt ".toByteArray())
            write(intToBytes(16))
            write(shortToBytes(1))
            write(shortToBytes(channels.toShort()))
            write(intToBytes(sampleRate))
            write(intToBytes(byteRate))
            write(shortToBytes((channels * bitsPerSample / 8).toShort()))
            write(shortToBytes(bitsPerSample.toShort()))
            write("data".toByteArray())
            write(intToBytes(pcm.size))
            write(pcm)
        }
        return out.toByteArray()
    }

    private fun intToBytes(value: Int) = byteArrayOf(
        (value and 0xFF).toByte(),
        ((value shr 8) and 0xFF).toByte(),
        ((value shr 16) and 0xFF).toByte(),
        ((value shr 24) and 0xFF).toByte(),
    )

    private fun shortToBytes(value: Short) = byteArrayOf(
        (value.toInt() and 0xFF).toByte(),
        ((value.toInt() shr 8) and 0xFF).toByte(),
    )
}
