package me.rerere.rikkahub.ui.pages.setting.files

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ImageNotFound01
import me.rerere.hugeicons.stroke.Pause
import me.rerere.hugeicons.stroke.Play
import me.rerere.rikkahub.R
import me.rerere.rikkahub.utils.fileSizeToString
import java.io.File

/**
 * 缓存条目详情面板。
 *
 * 和供应商选择、清理面板一样用底部面板而不是独立导航页：活在同一页里可以直接用
 * 列表已经读好的数据，也就不用为它往 RouteActivity 里加路由。面板只有
 * Hidden / Expanded 两态，展开后接近全屏，长文本滚动查看足够。
 *
 * OCR 顶部显示原图，TTS 顶部显示播放控件（和列表卡片共用同一个播放器实例）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CacheDetailSheet(
    kind: CacheKind,
    text: String,
    sizeBytes: Long,
    /** OCR 的原图；已被删除时为 null，显示占位 */
    imageFile: File?,
    /** TTS 的音频文件；OCR 时为 null */
    audioFile: File?,
    audioKey: String?,
    audioPlayer: CacheAudioPlayer,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )

    // 关掉面板就停播：面板是临时的，声音不该留在后台
    ModalBottomSheet(
        onDismissRequest = {
            audioPlayer.stop()
            onDismiss()
        },
        sheetState = sheetState,
    ) {
        // 高度分两层：外层固定成屏幕高度的八成（和供应商弹窗一致），内层再滚动。
        // 两层不能合并成一个节点：verticalScroll 会接管测量并把内容约束放宽到无限高，
        // 定高约束就传不下去，面板高度会退回由内容决定。
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.8f),
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(
                    text = stringResource(
                        when (kind) {
                            CacheKind.OCR -> R.string.setting_files_page_detail_ocr_title
                            CacheKind.TTS -> R.string.setting_files_page_detail_tts_title
                        }
                    ),
                    style = MaterialTheme.typography.titleLarge,
                )

                when (kind) {
                    CacheKind.OCR -> OcrPreview(imageFile)
                    CacheKind.TTS -> TtsPlayerBlock(
                        audioKey = audioKey,
                        audioFile = audioFile,
                        audioPlayer = audioPlayer,
                    )
                }

                Text(
                    text = sizeBytes.fileSizeToString(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Text(
                    text = text,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun OcrPreview(imageFile: File?) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(4f / 3f)
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        contentAlignment = Alignment.Center,
    ) {
        if (imageFile != null) {
            AsyncImage(
                model = imageFile,
                contentDescription = null,
                modifier = Modifier.fillMaxWidth(),
                contentScale = ContentScale.Fit,
            )
        } else {
            Icon(
                imageVector = HugeIcons.ImageNotFound01,
                contentDescription = null,
                modifier = Modifier.size(48.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** TTS 面板顶部的播放区：大按钮 + 进度条。 */
@Composable
private fun TtsPlayerBlock(
    audioKey: String?,
    audioFile: File?,
    audioPlayer: CacheAudioPlayer,
) {
    val state = audioPlayer.state
    val isThisPlaying = audioKey != null && state.key == audioKey && state.isPlaying
    val progress = if (state.durationMs > 0) {
        (state.positionMs.toFloat() / state.durationMs).coerceIn(0f, 1f)
    } else {
        0f
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        FilledTonalIconButton(
            onClick = {
                if (audioKey != null && audioFile != null) {
                    audioPlayer.toggle(audioKey, audioFile)
                }
            },
            modifier = Modifier.size(64.dp),
            shape = CircleShape,
            enabled = audioFile != null,
            colors = IconButtonDefaults.filledTonalIconButtonColors(
                containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
            ),
        ) {
            Icon(
                imageVector = if (isThisPlaying) HugeIcons.Pause else HugeIcons.Play,
                contentDescription = null,
                modifier = Modifier.size(32.dp),
            )
        }

        LinearProgressIndicator(
            progress = { progress },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .height(4.dp),
            color = MaterialTheme.colorScheme.tertiary,
            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        )
    }
}
