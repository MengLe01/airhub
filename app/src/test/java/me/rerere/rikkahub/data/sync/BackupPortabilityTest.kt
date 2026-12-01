package me.rerere.rikkahub.data.sync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.rikkahub.data.datastore.DEFAULT_SYSTEM_TTS_ID
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.tts.provider.TTSProviderSetting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

/**
 * 备份可移植性的纯 JSON 变换测试：导出时摘掉上游不认识的 TTS provider，恢复时再合并回来。
 * 这里不依赖 Android API，用和 [me.rerere.rikkahub.utils.JsonInstant] 同配置的 Json 构造数据。
 */
class BackupPortabilityTest {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val systemId = DEFAULT_SYSTEM_TTS_ID.toString()
    private val breezeId = "0b7e9c1a-3f52-4b8e-9c3d-5a1e2f4d6c70"
    private val futureId = "11111111-2222-3333-4444-555555555555"

    /** 上游 RikkaHub 认识的 13 个 TTS 子类型，AirHub 在它们之外多了 `breeze`。 */
    private val upstreamTtsTypes = setOf(
        "openai", "gemini", "system", "minimax", "qwen", "groq", "xai", "mimo",
        "elevenlabs", "step", "fish-audio", "volcengine", "deepseek",
    )

    private fun systemEntry(): String =
        """{"type":"system","id":"$systemId","name":"System TTS","speechRate":1.0,"pitch":1.0}"""

    private fun breezeEntry(id: String = breezeId): String =
        """{"type":"breeze","id":"$id","name":"Breeze TTS","apiKey":"brz_key","voiceId":"voc_x"}"""

    /** 当前代码还不认识的子类型，模拟「将来又加了 provider」的降级场景。 */
    private fun futureEntry(): String = """{"type":"future-tts","id":"$futureId","name":"Future TTS"}"""

    private fun portableObject(
        providers: List<String>,
        airhubProviders: List<String> = emptyList(),
        selected: String = systemId,
        airhubSelected: String? = null,
    ): JsonObject {
        val fields = mutableMapOf<String, JsonElement>("launchCount" to JsonPrimitive(3))
        fields["ttsProviders"] = JsonArray(providers.map { json.parseToJsonElement(it) })
        if (airhubProviders.isNotEmpty()) {
            fields[AIRHUB_TTS_PROVIDERS_KEY] = JsonArray(airhubProviders.map { json.parseToJsonElement(it) })
        }
        fields["selectedTTSProviderId"] = JsonPrimitive(selected)
        if (airhubSelected != null) {
            fields[AIRHUB_SELECTED_TTS_KEY] = JsonPrimitive(airhubSelected)
        }
        return JsonObject(fields)
    }

    private fun JsonElement.providerType(): String = jsonObject.getValue("type").jsonPrimitive.content

    private fun JsonObject.providerTypes(): List<String> = getValue("ttsProviders").jsonArray.map { it.providerType() }

    @Test
    fun `strip moves breeze providers out of ttsProviders`() {
        val stripped = stripNonUpstreamTtsProviders(portableObject(listOf(systemEntry(), breezeEntry())))

        assertEquals(listOf("system"), stripped.providerTypes())
        val extra = stripped.getValue(AIRHUB_TTS_PROVIDERS_KEY).jsonArray
        assertEquals(1, extra.size)
        assertEquals("breeze", extra[0].providerType())
        assertEquals(breezeId, extra[0].jsonObject.getValue("id").jsonPrimitive.content)
        // 选中项没变，就不该多写一个还原字段
        assertFalse(AIRHUB_SELECTED_TTS_KEY in stripped)
    }

    @Test
    fun `every type left in ttsProviders is known upstream`() {
        val stripped = stripNonUpstreamTtsProviders(
            portableObject(listOf(systemEntry(), breezeEntry(), breezeEntry(futureId))),
        )

        // 无法在这里复刻上游的解码器，退一步断言：留下的 type 全部在上游已知集合内，
        // 上游就不会因为未知 sealed 子类型让整份 settings.json 解码失败
        val types = stripped.providerTypes()
        assertTrue(types.all { it in upstreamTtsTypes })
        assertEquals(listOf("system"), types)
        // 摘出来之后剩下的内容仍能被当前代码整份解码
        val settings = json.decodeFromJsonElement<Settings>(stripped)
        assertEquals(1, settings.ttsProviders.size)
    }

    @Test
    fun `strip repoints selection away from a removed provider`() {
        val stripped = stripNonUpstreamTtsProviders(
            portableObject(listOf(systemEntry(), breezeEntry()), selected = breezeId),
        )

        assertEquals(systemId, stripped.getValue("selectedTTSProviderId").jsonPrimitive.content)
        assertEquals(breezeId, stripped.getValue(AIRHUB_SELECTED_TTS_KEY).jsonPrimitive.content)
    }

    @Test
    fun `strip leaves backups without breeze byte identical`() {
        val original = portableObject(listOf(systemEntry()))

        val stripped = stripNonUpstreamTtsProviders(original)

        // 没有要摘的条目时原样返回，序列化结果逐字节一致，旧备份不会因为这次改动变样
        assertSame(original, stripped)
        assertEquals(original.toString(), stripped.toString())
        assertFalse(AIRHUB_TTS_PROVIDERS_KEY in stripped)
        assertFalse(AIRHUB_SELECTED_TTS_KEY in stripped)
    }

    @Test
    fun `restore merges the stripped providers back`() {
        val stripped = stripNonUpstreamTtsProviders(
            portableObject(listOf(systemEntry(), breezeEntry()), selected = breezeId),
        )
        val settings = json.decodeFromJsonElement<Settings>(stripped)
        // 摘掉之后本地能解出来的只剩系统 TTS
        assertTrue(settings.ttsProviders.single() is TTSProviderSetting.SystemTTS)

        val restored = restoreAirhubTtsProviders(stripped, settings, json)

        assertEquals(2, restored.ttsProviders.size)
        val breeze = restored.ttsProviders.filterIsInstance<TTSProviderSetting.Breeze>().single()
        assertEquals(Uuid.parse(breezeId), breeze.id)
        assertEquals("voc_x", breeze.voiceId)
        assertEquals(Uuid.parse(breezeId), restored.selectedTTSProviderId)
    }

    @Test
    fun `restore keeps good entries when one is malformed`() {
        val settingsJson = portableObject(
            providers = listOf(systemEntry()),
            airhubProviders = listOf(breezeEntry(), futureEntry()),
            airhubSelected = breezeId,
        )
        val settings = json.decodeFromJsonElement<Settings>(settingsJson)

        val restored = restoreAirhubTtsProviders(settingsJson, settings, json)

        // 坏掉的那条跳过，好的那条照常还原，整体不失败
        assertEquals(2, restored.ttsProviders.size)
        assertTrue(restored.ttsProviders.any { it is TTSProviderSetting.Breeze })
        assertEquals(Uuid.parse(breezeId), restored.selectedTTSProviderId)
    }

    @Test
    fun `restore ignores an unknown selected provider id`() {
        val settingsJson = portableObject(
            providers = listOf(systemEntry()),
            airhubProviders = listOf(breezeEntry()),
            airhubSelected = "not-a-uuid",
        )
        val settings = json.decodeFromJsonElement<Settings>(settingsJson)

        val restored = restoreAirhubTtsProviders(settingsJson, settings, json)

        assertEquals(2, restored.ttsProviders.size)
        // 原值解析不出来时退回解码得到的选中项，不抛异常
        assertEquals(settings.selectedTTSProviderId, restored.selectedTTSProviderId)
    }

    @Test
    fun `restore is a no-op without the airhub field`() {
        val settingsJson = portableObject(listOf(systemEntry()))
        val settings = json.decodeFromJsonElement<Settings>(settingsJson)

        val restored = restoreAirhubTtsProviders(settingsJson, settings, json)

        assertSame(settings, restored)
        assertFalse(AIRHUB_TTS_PROVIDERS_KEY in settingsJson)
    }

    @Test
    fun `filter drops providers this build cannot decode`() {
        val original = portableObject(listOf(systemEntry(), breezeEntry(), futureEntry()))

        val (filtered, dropped) = filterDecodableTtsProviders(original, json)

        assertEquals(1, dropped)
        val remaining = filtered.providerTypes()
        assertEquals(listOf("system", "breeze"), remaining)
        assertFalse("future-tts" in remaining)
        // 过滤后的内容能整份解码，恢复流程才不会整份失败
        val settings = json.decodeFromJsonElement<Settings>(filtered)
        assertEquals(2, settings.ttsProviders.size)
    }

    @Test
    fun `filter leaves fully decodable settings untouched`() {
        val original = portableObject(listOf(systemEntry(), breezeEntry()))

        val (filtered, dropped) = filterDecodableTtsProviders(original, json)

        assertEquals(0, dropped)
        assertSame(original, filtered)
        assertNull(filtered[AIRHUB_TTS_PROVIDERS_KEY])
    }
}
