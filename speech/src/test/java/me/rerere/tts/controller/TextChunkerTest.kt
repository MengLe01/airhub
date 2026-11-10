package me.rerere.tts.controller

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextChunkerTest {
    private val chunker = TextChunker()

    /** 软分隔测试用的一段文字：28 字符，超过 minChunkLength，不会被合并。 */
    private val segment = "这是一段用于验证软分隔行为的长句子内容并且刻意写得比较长"

    private fun texts(text: String) = chunker.split(text).map { it.text }

    /**
     * 断言 [token] 没有被任意一个片段的边界切断。
     * 前提是拼接回原文（片段之间的空白已被 trim，所以测试文本里不要放空格）。
     */
    private fun assertTokenIntact(original: String, chunks: List<String>, token: String) {
        val joined = chunks.joinToString("")
        assertEquals("片段拼接后应当还原原文", original, joined)
        assertTrue("测试文本里应当包含 $token", joined.contains(token))

        // 每个片段末尾就是一个切点，切点只要落在 token 内部就说明被切断了
        val boundaries = mutableSetOf<Int>()
        var accumulated = 0
        chunks.dropLast(1).forEach {
            accumulated += it.length
            boundaries.add(accumulated)
        }

        var from = 0
        while (true) {
            val index = joined.indexOf(token, from)
            if (index < 0) break
            boundaries.forEach { boundary ->
                assertFalse(
                    "「$token」在偏移 $boundary 处被切断了",
                    boundary > index && boundary < index + token.length,
                )
            }
            from = index + 1
        }
    }

    @Test
    fun blankTextProducesNoChunks() {
        assertTrue(chunker.split("").isEmpty())
        assertTrue(chunker.split("   \n\n  ").isEmpty())
    }

    @Test
    fun doesNotSplitDecimalsDomainsAndVersions() {
        // 没有句号/问号这类硬分隔，整体超过 maxChunkLength，一定会走软分隔
        val unit = "圆周率是3.14，域名是example.com，版本是v1.2.3，"
        val text = unit.repeat(6)
        val chunks = texts(text)

        assertTrue("文本足够长，应该被切成多段", chunks.size > 1)
        assertTokenIntact(text, chunks, "3.14")
        assertTokenIntact(text, chunks, "example.com")
        assertTokenIntact(text, chunks, "v1.2.3")
        // 单个片段不该超长
        chunks.forEach { assertTrue("片段超长: ${it.length}", it.length <= 160) }
    }

    @Test
    fun keepsUrlsInOnePiece() {
        // URL 内部有 `.` 和 `/`，断点落在里面就不该切
        val filler = "这是一段用来把句子撑长的铺垫内容，"
        val url = "https://example.com/docs/v1.2/guide"
        val text = filler.repeat(5) + "文档地址是 $url 记得看一下，" + filler.repeat(5) + "最后再确认一遍。"
        val chunks = texts(text)

        val withUrl = chunks.filter { it.contains("https://") }
        assertTrue("长句应当被切开，且 URL 仍出现在某个片段里", withUrl.isNotEmpty())
        withUrl.forEach { chunk ->
            assertTrue("URL 被切断了: $chunk", chunk.contains(url))
        }
        assertEquals(text, chunks.joinToString(""))
    }

    @Test
    fun splitsLongParagraphOnSoftBreaksWithinLimit() {
        val text = List(8) { segment }.joinToString("，") + "，"
        val chunks = texts(text)

        assertTrue("长段落应该被切成多段", chunks.size > 1)
        // 每段都来自完整的软分隔片段（>= minChunkLength），所以不会被合并超长
        chunks.forEach { chunk ->
            assertTrue("片段超过 maxChunkLength: ${chunk.length}", chunk.length <= 160)
        }
        assertEquals(text, chunks.joinToString(""))
    }

    @Test
    fun cutsOnHardBreaks() {
        val sentenceA = "${segment}。"
        val sentenceB = "${segment}！"
        val chunks = texts(sentenceA + sentenceB)
        assertEquals(listOf(sentenceA, sentenceB), chunks)
    }

    @Test
    fun mergesShortTailIntoPreviousChunk() {
        // 「好。」只有两个字，单独发一次请求不值得，应当并进前一段
        val text = "今天天气非常好，我们一起去公园散步吧。好。"
        val chunks = texts(text)
        assertEquals(1, chunks.size)
        assertEquals(text, chunks.first())
    }

    @Test
    fun mergesShortFragmentAfterLongSentence() {
        val head = "${segment}。"
        val chunks = texts(head + "好。")
        assertEquals(1, chunks.size)
        assertEquals("$head好。", chunks.first())
    }

    @Test
    fun assignsSequentialIndexes() {
        val chunks = chunker.split("${segment}。${segment}！${segment}？")
        assertEquals(chunks.indices.toList(), chunks.map { it.index })
    }

    @Test
    fun defaultMaxChunkLengthStaysAt160() {
        // 上限刻意不调大：各家 provider 接受的最长文本不一样
        val chunks = chunker.split(segment.repeat(10))
        assertTrue(chunks.all { it.text.length <= 160 })
    }
}
