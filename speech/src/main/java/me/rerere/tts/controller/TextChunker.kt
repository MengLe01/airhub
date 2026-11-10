package me.rerere.tts.controller

/**
 * 把长文本切成可以送进 TTS 请求的片段。
 *
 * 切分分两级：
 * - 硬分隔（`。！？!?` 和换行）遇到就切，切出来的每一句都是独立的候选片段；
 * - 软分隔（`，、,;；:：` 和 `.`）只在单个句子超过 [maxChunkLength] 时才用。
 *   其中 `.` 必须「后面跟空白或位于结尾」才算分隔符，避免把 `3.14`、`example.com`、
 *   `v1.2.3`、`U.S.` 这类内容拦腰切断；断点落在 URL 内部时也会跳过。
 *
 * 另外，短于 [minChunkLength] 的片段会并进前一个片段 —— 不值得单独为「好。」发一次请求。
 */
class TextChunker(
    private val maxChunkLength: Int = 160,
    private val minChunkLength: Int = 24,
) {
    fun split(text: String): List<TtsChunk> {
        if (text.isBlank()) return emptyList()

        val fragments = splitByHardBreaks(text).flatMap { sentence ->
            if (sentence.length <= maxChunkLength) {
                listOf(sentence)
            } else {
                packSoftPieces(splitBySoftBreaks(sentence))
            }
        }

        return mergeShortFragments(fragments).mapIndexed { index, value ->
            TtsChunk(index = index, text = value)
        }
    }

    /** 硬分隔：句末标点与换行，遇到一定切。 */
    private fun splitByHardBreaks(text: String): List<String> =
        text.split(HARD_BREAK_REGEX)
            .map { it.trim() }
            .filter { it.isNotEmpty() }

    /** 软分隔：只在句子太长时才切，切点带上标点，保证读起来不断气。 */
    private fun splitBySoftBreaks(sentence: String): List<String> {
        val pieces = mutableListOf<String>()
        val builder = StringBuilder()
        var cursor = 0
        while (cursor < sentence.length) {
            builder.append(sentence[cursor])
            cursor++
            if (!isSoftBreakCandidate(sentence, cursor - 1)) continue
            // 断点必须落在「词」之外：URL / 域名 / 路径里的点不能切
            if (insideUrlLikeToken(sentence, cursor)) continue
            val piece = builder.toString().trim()
            if (piece.isNotEmpty()) pieces.add(piece)
            builder.setLength(0)
        }
        val tail = builder.toString().trim()
        if (tail.isNotEmpty()) pieces.add(tail)
        return pieces
    }

    private fun isSoftBreakCandidate(text: String, index: Int): Boolean {
        val char = text[index]
        if (char in SOFT_BREAK_CHARS) return true
        // 英文句点只有「后面是空白/换行或已经到结尾」才算分隔符，否则它属于小数、域名或版本号
        return char == '.' && (index + 1 >= text.length || text[index + 1].isWhitespace())
    }

    /**
     * 判断断点是否落在 URL 这类连续非空白串里面。
     * 认得三种形态：含 `://` 的链接、以 `www.` 开头的域名、形如 `a.b/c` 的域名 + 路径。
     */
    private fun insideUrlLikeToken(text: String, breakIndex: Int): Boolean {
        var start = breakIndex
        while (start > 0 && !text[start - 1].isWhitespace()) start--
        var end = breakIndex
        while (end < text.length && !text[end].isWhitespace()) end++
        val token = text.substring(start, end)
        if (token.contains("://") || token.contains("www.")) return true
        val slash = token.indexOf('/')
        return slash >= 0 && token.substring(0, slash).contains('.')
    }

    /**
     * 把软分隔出来的片段打包成尽量接近 [maxChunkLength] 的片段。
     * 单个片段本身就超长（整句没有任何可用断点）时只能按长度硬切。
     */
    private fun packSoftPieces(pieces: List<String>): List<String> {
        val result = mutableListOf<String>()
        val builder = StringBuilder()

        fun flush() {
            val value = builder.toString().trim()
            if (value.isNotEmpty()) result.add(value)
            builder.setLength(0)
        }

        pieces.forEach { piece ->
            val value = piece.trim()
            if (value.isEmpty()) return@forEach
            if (value.length > maxChunkLength) {
                flush()
                result.addAll(sliceByLength(value))
                return@forEach
            }
            if (builder.isNotEmpty() && builder.length + value.length > maxChunkLength) flush()
            builder.append(value)
        }
        flush()
        return result
    }

    /** 实在没有断点可用时的兜底：按长度硬切。 */
    private fun sliceByLength(value: String): List<String> =
        value.chunked(maxChunkLength)
            .map { it.trim() }
            .filter { it.isNotEmpty() }

    /**
     * 太短的片段不值得单独发一次合成请求，并进前一个片段。
     * 合并后可能比 [maxChunkLength] 多出不到 [minChunkLength] 个字符，但比多跑一次接口划算。
     */
    private fun mergeShortFragments(fragments: List<String>): List<String> {
        if (fragments.size < 2) return fragments
        val merged = ArrayList<String>(fragments.size)
        fragments.forEach { fragment ->
            if (merged.isNotEmpty() && fragment.length < minChunkLength) {
                merged[merged.size - 1] = merged.last() + fragment
            } else {
                merged.add(fragment)
            }
        }
        return merged
    }

    private companion object {
        /** 硬分隔：句末标点与换行（用后向断言切，标点保留在前一段末尾）。 */
        val HARD_BREAK_REGEX = "(?<=[。！？!?\\n])".toRegex()

        /** 软分隔：逗号、顿号、分号、冒号。 */
        val SOFT_BREAK_CHARS = charArrayOf('，', '、', ',', ';', '；', ':', '：')
    }
}

/**
 * 一个待合成的文本分片。
 *
 * [index] 是分片在本次朗读里的顺序（0 起）；[id] 是由「供应商配置 + 文本」派生的稳定 UUID，
 * 用作内存缓存的键，同一段文字在任何时候都会得到同一个 ID；
 * [cacheKey] 是同一份内容的 SHA-256（见 [TtsDiskCache.cacheKeyFor]），写磁盘缓存时直接当文件名，
 * 跨进程重启也能命中上次合成好的音频。
 */
data class TtsChunk(
    val id: java.util.UUID = java.util.UUID.randomUUID(),
    val index: Int,
    val text: String,
    val cacheKey: String = "",
)
