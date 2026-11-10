package me.rerere.tts.controller

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TtsDiskCacheKeyTest {
    private val fingerprint = "id=1;model=breeze-tts-2;voiceId=voc_test"
    private val text = "这是一段用于测试磁盘缓存键的文本。"

    @Test
    fun sameInputProducesSameKey() {
        assertEquals(
            TtsDiskCache.cacheKeyFor(fingerprint, text),
            TtsDiskCache.cacheKeyFor(fingerprint, text),
        )
    }

    @Test
    fun differentFingerprintProducesDifferentKey() {
        assertNotEquals(
            TtsDiskCache.cacheKeyFor(fingerprint, text),
            TtsDiskCache.cacheKeyFor("id=1;model=breeze-tts-2;voiceId=voc_other", text),
        )
    }

    @Test
    fun differentTextProducesDifferentKey() {
        assertNotEquals(
            TtsDiskCache.cacheKeyFor(fingerprint, text),
            TtsDiskCache.cacheKeyFor(fingerprint, "$text 再来一句。"),
        )
    }

    @Test
    fun keyIs64LowercaseHexChars() {
        val key = TtsDiskCache.cacheKeyFor(fingerprint, text)
        assertEquals(64, key.length)
        assertTrue("只能是小写十六进制: $key", key.all { it in '0'..'9' || it in 'a'..'f' })
    }

    @Test
    fun textLengthIsPartOfThePayload() {
        // payload 里带了文本长度，所以「拼接歧义」的输入不会撞键
        assertNotEquals(
            TtsDiskCache.cacheKeyFor(fingerprint, "ab"),
            TtsDiskCache.cacheKeyFor("${fingerprint}a", "b"),
        )
    }

    @Test
    fun matchesStableChunkIdPayload() {
        // 与 TtsController.stableChunkId 使用同一份 payload：同样的输入，内存键和磁盘键一一对应
        val expected = java.security.MessageDigest.getInstance("SHA-256")
            .digest((fingerprint + '\u0000' + text.length + '\u0000' + text).toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xFF) }
        assertEquals(expected, TtsDiskCache.cacheKeyFor(fingerprint, text))
    }
}
