package me.rerere.rikkahub.data.ai.transformers

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.core.net.toFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.Modality
import me.rerere.ai.provider.ProviderManager
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.UsageRecorder
import me.rerere.rikkahub.data.ai.UsageSource
import me.rerere.rikkahub.data.ai.UsageTag
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.data.files.FileUtils
import org.koin.core.component.KoinComponent
import org.koin.core.component.get
import java.io.File

private const val TAG = "OcrTransformer"

object OcrTransformer : InputMessageTransformer, KoinComponent {
    private val cache by lazy { OcrCache(get<Context>()) }

    override suspend fun transform(
        ctx: TransformerContext,
        messages: List<UIMessage>,
    ): List<UIMessage> {
        if (ctx.model.inputModalities.contains(Modality.IMAGE)) {
            return messages
        }

        val hasImages = messages.any { message ->
            message.parts.any { it is UIMessagePart.Image && it.url.startsWith("file:") }
        }
        if (!hasImages) return messages

        return withContext(Dispatchers.IO) {
            try {
                ctx.processingStatus.value = "正在识别图片..."
                messages.map { message ->
                    message.copy(
                        parts = message.parts.map { part ->
                            when {
                                part is UIMessagePart.Image && part.url.startsWith("file:") -> {
                                    UIMessagePart.Text(performOcr(part))
                                }

                                else -> part
                            }
                        }
                    )
                }
            } finally {
                ctx.processingStatus.value = null
            }
        }
    }

    suspend fun performOcr(part: UIMessagePart.Image): String = runCatching {
        val settings = get<SettingsStore>().settingsFlow.value
        val model = settings.findModelById(settings.ocrModelId) ?: return "[Image]"
        val providerSetting = model.findProvider(settings.providers) ?: return "[Image]"

        // 键和相对路径需要原文件信息；拿不到（例如原图不在 filesDir 里）就跳过缓存直接识别
        val cached = buildCacheKey(part.url, model.id.toString())
        val promptHash = OcrCache.promptHashOf(settings.ocrPrompt)

        if (cached != null) {
            cache.get(cached.first, promptHash)?.let { entry ->
                Log.i(TAG, "performOcr: cache hit for ${cached.second}")
                return entry.text
            }
        }

        val provider = get<UsageRecorder>().wrap(
            get<ProviderManager>().getProviderByType(providerSetting),
            UsageTag(UsageSource.OCR),
        )
        val result = provider.generateText(
            providerSetting = providerSetting,
            messages = listOf(
                UIMessage.system(settings.ocrPrompt),
                UIMessage(
                    role = MessageRole.USER,
                    parts = listOf(UIMessagePart.Image(part.url))
                )
            ),
            params = TextGenerationParams(
                model = model,
                customHeaders = model.customHeaders,
                customBody = model.customBodies,
            ),
        )
        val content = result.message.toText().ifBlank { "[ERROR, OCR failed]" }
        Log.i(TAG, "performOcr: ${content.length} chars")
        val ocrResult = """
            <image_file_ocr>
               $content
            </image_file_ocr>
            * The image_file_ocr tag contains a description of an image that the user uploaded to you, not the user's prompt.
        """.trimIndent()

        if (cached != null) {
            cache.put(
                key = cached.first,
                relativePath = cached.second,
                text = ocrResult,
                modelId = model.id.toString(),
                promptHash = promptHash,
            )
        }
        ocrResult
    }.getOrElse {
        "[ERROR, OCR failed: $it]"
    }

    /**
     * 由「相对路径 + 文件大小 + OCR 模型」算出缓存键，同时返回相对路径供写入使用。
     *
     * 原图不在 `filesDir` 里（例如外部图片）或读不到大小时返回 null，此时不缓存。
     */
    private fun buildCacheKey(url: String, modelId: String): Pair<String, String>? {
        val file = url.toFileOrNull() ?: return null
        val relativePath = FileUtils.getRelativePathInFilesDir(get<Context>().filesDir, file)
            ?: return null
        val size = runCatching { file.length() }.getOrNull() ?: return null
        if (size <= 0L) return null
        return OcrCache.cacheKeyFor(relativePath, size, modelId) to relativePath
    }

    private fun String.toFileOrNull(): File? = runCatching { Uri.parse(this).toFile() }.getOrNull()
}
