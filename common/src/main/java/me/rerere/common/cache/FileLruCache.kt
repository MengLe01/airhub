package me.rerere.common.cache

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private const val TAG = "FileLruCache"

/** 缓存目录里一条文件的快照。只做 stat，不读内容。 */
data class CacheFileInfo(
    val file: File,
    val size: Long,
    /** 最近使用时间（毫秒），取文件的 lastModified */
    val lastUsed: Long,
) {
    /** 去扩展名的基名，用来把同一组文件（音频 + 元数据）归到一起 */
    val key: String get() = file.name.substringBeforeLast('.')
}

/**
 * 目录型文件缓存，按「最近使用时间」做 LRU 淘汰。
 *
 * 为什么用文件 mtime 当最近使用时间：`Touch` 一次只更新 inode 元数据，不重写数据，
 * 成本可以忽略；而且进程重启后顺序仍然在，不需要额外交付一个索引文件（索引文件每次
 * 命中都要整体重写，是 O(条目数) 的开销）。
 *
 * 淘汰条件同时看总字节数与条目数，任一超限就从最久未使用的开始删。
 */
class FileLruCache(
    val directory: File,
    private val maxBytes: Long,
    private val maxEntries: Int,
) {
    /** 列出目录下的文件；跳过临时文件与子目录。只 stat，不读内容。 */
    fun list(): List<CacheFileInfo> = runCatching {
        directory.listFiles()
            ?.asSequence()
            ?.filter { it.isFile && !it.name.endsWith(TEMP_SUFFIX) }
            ?.map { file ->
                CacheFileInfo(
                    file = file,
                    size = file.length(),
                    lastUsed = file.lastModified(),
                )
            }
            ?.sortedByDescending { it.lastUsed }
            ?.toList()
            .orEmpty()
    }.onFailure { Log.w(TAG, "list failed for ${directory.name}", it) }
        .getOrDefault(emptyList())

    /** 当前占用（字节）。 */
    fun totalBytes(): Long = list().sumOf { it.size }

    /** 当前条目数。 */
    fun entryCount(): Int = list().size

    /** 把一条标记成「刚刚用过」。 */
    fun touch(file: File) {
        runCatching { file.setLastModified(System.currentTimeMillis()) }
    }

    /** 超过字节数或条目数上限时，从最久未使用的开始删到上限以内。 */
    suspend fun evictIfNeeded(): Int = withContext(Dispatchers.IO) {
        runCatching {
            var files = list()
            var totalBytes = files.sumOf { it.size }
            if (totalBytes <= maxBytes && files.size <= maxEntries) return@runCatching 0

            var removed = 0
            // list() 已按 lastUsed 降序，从尾部（最久未用）开始删
            for (info in files.asReversed()) {
                if (totalBytes <= maxBytes && files.size - removed <= maxEntries) break
                if (info.file.delete()) {
                    totalBytes -= info.size
                    removed++
                }
            }
            if (removed > 0) Log.i(TAG, "evicted $removed file(s) in ${directory.name}")
            removed
        }.onFailure { Log.w(TAG, "evict failed for ${directory.name}", it) }
            .getOrDefault(0)
    }

    /** 清空整个缓存目录。 */
    suspend fun clear(): Int = withContext(Dispatchers.IO) {
        runCatching {
            val files = directory.listFiles()?.count { it.isFile } ?: 0
            directory.listFiles()?.forEach { it.delete() }
            files
        }.onFailure { Log.w(TAG, "clear failed for ${directory.name}", it) }
            .getOrDefault(0)
    }

    private companion object {
        /** 尚未 rename 生效的临时文件，遍历和淘汰都要跳过。 */
        const val TEMP_SUFFIX = ".tmp"
    }
}
