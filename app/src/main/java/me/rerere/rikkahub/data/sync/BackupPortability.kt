package me.rerere.rikkahub.data.sync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import me.rerere.rikkahub.data.datastore.DEFAULT_SYSTEM_TTS_ID
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.tts.provider.TTSProviderSetting
import kotlin.uuid.Uuid

/**
 * 备份文件的可移植性处理：让 AirHub 导出的备份能被上游 RikkaHub 正常恢复，
 * 同时把 AirHub 独有的配置额外存一份，供 AirHub 自己恢复时还原。
 *
 * 为什么导出时必须把非上游 TTS provider 摘出去：
 * - [TTSProviderSetting] 是 `@Serializable sealed class`，多态解码靠 `type` 字段找子类序列化器。
 *   上游只认识 13 个子类型，遇到 `"breeze"` 这种它没有的 `type` 会直接抛 SerializationException，
 *   导致**整份 settings.json 解码失败**，也就是这份备份在上游完全恢复不了。
 * - 反过来，上游对 Settings 里**未知的顶层字段**是忽略的（`ignoreUnknownKeys = true`），
 *   对 zip 里**不认识的条目**是静默跳过的。所以把 Breeze 条目挪到一个上游不认识的顶层字段里最安全：
 *   上游照常恢复，只是少了 Breeze 的配置；AirHub 自己恢复时再把这段读回来合并。
 * - 另一个方向（上游备份 → AirHub 恢复）不受影响：AirHub 是上游的超集，上游写出的 settings.json
 *   里不会出现 AirHub 独有的子类型，走的是和以前完全一样的解码路径，这里只是多了一次
 *   「全部能解出来就原样返回」的探测。
 *
 * 本文件只做 JsonObject / Settings 层面的纯变换，不碰文件、Android API 和网络，便于单测。
 */

/** 导出时被摘下来的 AirHub 独有 TTS provider 列表所在的上游未知顶层字段。 */
internal const val AIRHUB_TTS_PROVIDERS_KEY = "airhubTtsProviders"

/** 导出时选中的 TTS 被改写前的原值，恢复时用它把选中项改回去。 */
internal const val AIRHUB_SELECTED_TTS_KEY = "airhubSelectedTtsProviderId"

/** 导出备份时需要从 `ttsProviders` 里摘掉的 serialName：上游不认识这些子类型，见到会让整份备份失败。 */
internal val EXPORTED_EXCLUDED_TTS_TYPES = setOf("breeze")

private const val TTS_PROVIDERS_KEY = "ttsProviders"
private const val SELECTED_TTS_KEY = "selectedTTSProviderId"
private const val TYPE_KEY = "type"
private const val ID_KEY = "id"

/**
 * 导出备份前调用：把 `ttsProviders` 里上游不认识的条目摘到 [AIRHUB_TTS_PROVIDERS_KEY]，
 * 并在必要时把 `selectedTTSProviderId` 改写成一个上游一定有的 id。
 *
 * 没有任何需要摘掉的条目时**原样返回**（同一个实例），保证旧备份的字节不因为这次改动而变化。
 */
internal fun stripNonUpstreamTtsProviders(settingsJson: JsonObject): JsonObject {
    val providers = settingsJson[TTS_PROVIDERS_KEY] as? JsonArray ?: return settingsJson
    val removed = providers.filter { it.isExcludedFromUpstreamExport() }
    if (removed.isEmpty()) return settingsJson

    val kept = providers.filter { !it.isExcludedFromUpstreamExport() }
    val stripped = settingsJson.toMutableMap()
    stripped[TTS_PROVIDERS_KEY] = JsonArray(kept)
    stripped[AIRHUB_TTS_PROVIDERS_KEY] = JsonArray(removed)

    // 选中项指向被摘掉的条目时改指系统 TTS：它始终在 ttsProviders 里（设置页不允许删除，
    // 读盘规整时也会补回来），改写后上游不会拿到一个悬空的选中 id。原值单独存一份供 AirHub 还原。
    val removedIds = removed.mapNotNullTo(mutableSetOf<String>()) { it.stringField(ID_KEY) }
    val selected = settingsJson.stringField(SELECTED_TTS_KEY)
    if (selected != null && selected in removedIds) {
        val fallback = DEFAULT_SYSTEM_TTS_ID.toString()
        stripped[SELECTED_TTS_KEY] = JsonPrimitive(fallback)
        if (selected != fallback) {
            stripped[AIRHUB_SELECTED_TTS_KEY] = JsonPrimitive(selected)
        }
    }
    return JsonObject(stripped)
}

/**
 * 恢复备份时调用：把 [AIRHUB_TTS_PROVIDERS_KEY] 里 AirHub 独有的 TTS provider 合并回 Settings。
 *
 * 每条单独解码，某条数据坏了只丢这一条，不让一条坏数据毁掉整份设置恢复。
 * 字段不存在时原样返回（上游备份、以及没配过 AirHub 独有 provider 的备份都是这种情况）。
 */
internal fun restoreAirhubTtsProviders(settingsJson: JsonObject, settings: Settings, json: Json): Settings {
    val extra = settingsJson[AIRHUB_TTS_PROVIDERS_KEY] as? JsonArray ?: return settings
    val restored = extra.mapNotNull { element ->
        runCatching { json.decodeFromJsonElement<TTSProviderSetting>(element) }.getOrNull()
    }
    val restoredSelected = settingsJson.stringField(AIRHUB_SELECTED_TTS_KEY)
        ?.let { raw -> runCatching { Uuid.parse(raw) }.getOrNull() }
    return settings.copy(
        ttsProviders = settings.ttsProviders + restored,
        // 只有这条 provider 真的还原出来了才改选中项，否则会让选中项指向一个不存在的 id
        selectedTTSProviderId = restoredSelected
            ?.takeIf { id -> restored.any { provider -> provider.id == id } }
            ?: settings.selectedTTSProviderId,
    )
}

/**
 * 恢复备份时的安全网：逐条试解 `ttsProviders`，把当前代码解不出来的条目（比如将来又加了新 provider，
 * 却拿旧版 AirHub 恢复备份）丢掉，其余保留，避免一条未知子类型让整份备份恢复失败。
 *
 * @return 过滤后的 JsonObject（没有需要丢弃的条目时是原实例）与丢弃的条数。
 */
internal fun filterDecodableTtsProviders(settingsJson: JsonObject, json: Json): Pair<JsonObject, Int> {
    val providers = settingsJson[TTS_PROVIDERS_KEY] as? JsonArray ?: return settingsJson to 0
    val decodable = mutableListOf<JsonElement>()
    var dropped = 0
    for (element in providers) {
        // TTSProviderSetting 的序列化器对未知子类型抛 SerializationException，正好用来做检测
        val decoded = runCatching { json.decodeFromJsonElement<TTSProviderSetting>(element) }
        if (decoded.isSuccess) {
            decodable += element
        } else {
            dropped++
        }
    }
    if (dropped == 0) return settingsJson to 0
    val filtered = settingsJson + (TTS_PROVIDERS_KEY to JsonArray(decodable))
    return JsonObject(filtered) to dropped
}

/** 该条目是否是导出到上游时要摘掉的 TTS provider（按多态解码用的 `type` 判断）。 */
private fun JsonElement.isExcludedFromUpstreamExport(): Boolean {
    val type = stringField(TYPE_KEY) ?: return false
    return type in EXPORTED_EXCLUDED_TTS_TYPES
}

/** 取字符串字段；不是 JSON 字符串（缺失、null、数字等）时返回 null。 */
private fun JsonElement.stringField(key: String): String? {
    val primitive = ((this as? JsonObject)?.get(key) as? JsonPrimitive) ?: return null
    return if (primitive.isString) primitive.content else null
}
