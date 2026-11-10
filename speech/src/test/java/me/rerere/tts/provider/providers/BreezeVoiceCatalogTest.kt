package me.rerere.tts.provider.providers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BreezeVoiceCatalogTest {
    @Test
    fun parsesPageWithPagingInfo() {
        val page = parseBreezeVoicePage(
            """
            {
              "voices": [
                {
                  "voice_id": "voc_a",
                  "name": "我的音色",
                  "language_code": "zh",
                  "description": "克隆自参考音频",
                  "is_favorited": true,
                  "tags": ["温柔", "旁白"]
                },
                {
                  "voice_id": "voc_b",
                  "name": "收藏的音色",
                  "is_favorited": true,
                  "tags": []
                }
              ],
              "has_more": true,
              "next_page_token": "tok_2",
              "total": 120,
              "page": 1,
              "page_size": 100
            }
            """.trimIndent()
        )

        assertEquals(2, page.voices.size)
        assertTrue(page.hasMore)
        assertEquals("tok_2", page.nextPageToken)

        val first = page.voices[0]
        assertEquals("voc_a", first.id)
        assertEquals("我的音色", first.name)
        assertEquals("zh", first.languageCode)
        assertEquals("克隆自参考音频", first.description)
        assertTrue(first.isFavorited)
        assertEquals(listOf("温柔", "旁白"), first.tags)

        val second = page.voices[1]
        assertTrue(second.isFavorited)
        assertTrue(second.tags.isEmpty())
        assertNull(second.languageCode)
    }

    @Test
    fun parsesLastPage() {
        val page = parseBreezeVoicePage(
            """
            {"voices":[{"voice_id":"voc_last","name":"最后一个"}],"has_more":false,"next_page_token":null}
            """.trimIndent()
        )

        assertEquals(1, page.voices.size)
        assertFalse(page.hasMore)
        assertNull(page.nextPageToken)
        // 缺省字段按「未收藏、无标签」处理
        assertFalse(page.voices.single().isFavorited)
        assertTrue(page.voices.single().tags.isEmpty())
    }

    @Test
    fun missingPagingFieldsMeanNoMorePages() {
        val page = parseBreezeVoicePage("""{"voices":[]}""")
        assertTrue(page.voices.isEmpty())
        assertFalse("缺省不能当作还有下一页，否则会无限翻页", page.hasMore)
        assertNull(page.nextPageToken)

        // 空 token 也当成「没有下一页」
        val blankToken = parseBreezeVoicePage(
            """{"voices":[],"has_more":true,"next_page_token":"  "}"""
        )
        assertNull(blankToken.nextPageToken)
    }

    @Test
    fun skipsDirtyEntries() {
        val page = parseBreezeVoicePage(
            """
            {
              "voices": [
                {"voice_id": "", "name": "没有 id"},
                {"name": "缺 voice_id"},
                "这压根不是对象",
                null,
                {"voice_id": "voc_ok"}
              ],
              "has_more": false
            }
            """.trimIndent()
        )

        assertEquals(1, page.voices.size)
        val voice = page.voices.single()
        assertEquals("voc_ok", voice.id)
        // 没有 name 时回落到 id，避免设置页出现空条目
        assertEquals("voc_ok", voice.name)
    }

    @Test
    fun ignoresNonArrayTagsAndBlankTags() {
        val page = parseBreezeVoicePage(
            """
            {
              "voices": [
                {"voice_id": "voc_string_tags", "tags": "温柔"},
                {"voice_id": "voc_blank_tags", "tags": ["", "  ", "新闻"]}
              ],
              "has_more": false
            }
            """.trimIndent()
        )

        assertEquals(2, page.voices.size)
        assertTrue(page.voices[0].tags.isEmpty())
        assertEquals(listOf("新闻"), page.voices[1].tags)
    }

    @Test
    fun missingVoicesArrayProducesEmptyPage() {
        val page = parseBreezeVoicePage("""{"has_more":false}""")
        assertTrue(page.voices.isEmpty())
        assertFalse(page.hasMore)
    }

    @Test
    fun summaryDefaultsToNotFavorited() {
        val summary = BreezeVoiceSummary(id = "voc_x", name = "x")
        assertFalse(summary.isFavorited)
        assertTrue(summary.tags.isEmpty())
    }
}
