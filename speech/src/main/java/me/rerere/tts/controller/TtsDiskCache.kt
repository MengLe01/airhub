package me.rerere.tts.controller

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rerere.tts.model.AudioFormat
import me.rerere.tts.model.TTSResponse
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest

private const val TAG = "TtsDiskCache"

/** 缓存文件的魔数：前 4 字节固定是 "TTSD"，用来确认这不是别的什么文件。 */
private val MAGIC = byteArrayOf('T'.code.toByte(), 'T'.code.toByte(), 'S'.code.toByte(), 'D'.code.toByte())

/** 文件头长度：4 字节魔数 + 1 字节 format ordinal + 4 字节 sampleRate（0 表示 null）。 */
private const val HEADER_SIZE = 4 + 1 + 4

/** 磁盘缓存总大小上限。 */
private const val MAX_CACHE_BYTES = 128L * 1024 * 1024

/** 尚未 rename 生效的临时文件后缀，淘汰时要跳过。 */
private const val TEMP_SUFFIX = ".tmp"

private const val HEX_DIGITS = "0123456789abcdef"

/**
 * 合成音频的磁盘缓存（`context.cacheDir/tts/`）。
 *
 * 一个条目一个文件，文件名是内容键的 SHA-256 十六进制串（[cacheKeyFor]），
 * 内容是自己拼的轻量容器：`4 字节魔数 + 1 字节 format ordinal + 4 字节 sampleRate + 原始音频字节`。
 * 没有用序列化框架，是为了读的时候不需要分配多余对象、也不怕版本升级读不出来。
 *
 * 写入先落到 `xxx.tmp` 再 `renameTo` 原子生效：进程被杀时最坏只会留下一个临时文件，
 * 不会出现「一半新一半旧」的坏条目。
 */
class TtsDiskCache(context: Context) {
    private val directory = File(context.applicationContext.cacheDir, "tts")

    /** 读一条缓存；不存在、损坏或不是合法键都返回 null。命中时刷新 mtime 做近似 LRU。 */
    suspend fun get(key: String): TTSResponse? = withContext(Dispatchers.IO) {
        if (!isValidKey(key)) return@withContext null
        val file = File(directory, key)
        if (!file.isFile) return@withContext null

        val response = runCatching { readEntry(file) }.getOrNull()
        if (response == null) {
            // 读到半截/损坏的文件不能留，否则每次都会读到同一份坏数据
            Log.w(TAG, "drop corrupted cache entry: $key")
            file.delete()
            return@withContext null
        }
        // 用修改时间近似 LRU：命中的条目踢到队尾，淘汰时最后才轮到它
        file.setLastModified(System.currentTimeMillis())
        response
    }

    /** 写一条缓存；写失败就放弃这次缓存，不影响调用方。写完后顺手做一轮淘汰。 */
    suspend fun put(key: String, response: TTSResponse) {
        withContext(Dispatchers.IO) {
            if (!isValidKey(key)) return@withContext
            val written = runCatching {
                directory.mkdirs()
                val temp = File(directory, key + TEMP_SUFFIX)
                temp.writeBytes(encodeEntry(response))
                val target = File(directory, key)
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
            evictIfNeeded()
        }
    }

    /** 清空整个磁盘缓存。 */
    suspend fun clear() {
        withContext(Dispatchers.IO) {
            runCatching {
                directory.listFiles()?.forEach { it.delete() }
            }
        }
    }

    /** 总大小超过上限时，按 mtime 从旧到新删到上限以下。跳过尚未生效的临时文件。 */
    private fun evictIfNeeded() {
        runCatching {
            val files = directory.listFiles()
                ?.filter { it.isFile && !it.name.endsWith(TEMP_SUFFIX) }
                .orEmpty()
            var totalBytes = files.sumOf { it.length() }
            if (totalBytes <= MAX_CACHE_BYTES) return@runCatching

            files.sortedBy { it.lastModified() }.forEach { file ->
                if (totalBytes <= MAX_CACHE_BYTES) return@runCatching
                val length = file.length()
                if (file.delete()) totalBytes -= length
            }
        }.onFailure { Log.w(TAG, "evict failed", it) }
    }

    private fun encodeEntry(response: TTSResponse): ByteArray {
        val header = ByteBuffer.allocate(HEADER_SIZE)
            .put(MAGIC)
            .put(response.format.ordinal.toByte())
            .putInt(response.sampleRate ?: 0)
            .array()
        return header + response.audioData
    }

    private fun readEntry(file: File): TTSResponse? {
        val bytes = file.readBytes()
        // 只有文件头说明音频是空的，直接当损坏处理
        if (bytes.size <= HEADER_SIZE) return null

        val buffer = ByteBuffer.wrap(bytes)
        val magic = ByteArray(MAGIC.size).also { buffer.get(it) }
        if (!magic.contentEquals(MAGIC)) return null

        val formatOrdinal = buffer.get().toInt() and 0xFF
        val sampleRate = buffer.getInt()
        val audioData = bytes.copyOfRange(HEADER_SIZE, bytes.size)
        if (audioData.isEmpty()) return null

        val format = AudioFormat.entries.getOrNull(formatOrdinal) ?: return null
        return TTSResponse(
            audioData = audioData,
            format = format,
            sampleRate = sampleRate.takeIf { it > 0 },
        )
    }

    /** 只接受 64 位小写十六进制，避免 key 被当成相对路径写到缓存目录外面。 */
    private fun isValidKey(key: String): Boolean =
        key.length == 64 && key.all { it in '0'..'9' || it in 'a'..'f' }

    companion object {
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
    }
}
