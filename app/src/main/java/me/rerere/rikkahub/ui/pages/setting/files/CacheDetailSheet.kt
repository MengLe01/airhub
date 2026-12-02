package me.rerere.rikkahub.ui.pages.setting.files

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material3.ProgressIndicatorDefaults
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
        BoxWithConstraints {
            // 只限最大高度，下限交给内容：不用 fillMaxHeight，它会把面板**固定**成这个比例，
            // 内容短的时候下面留一大片空白。heightIn 才是「内容少就按内容高、内容多才撑到上限再滚动」。
            // 上限取九成，和「拉取模型」那个面板（SettingProviderDetailPage 里的 fillMaxHeight(0.9f)）一致。
            val maxSheetHeight = maxHeight * 0.9f
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = maxSheetHeight)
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
    val rawProgress = if (state.durationMs > 0) {
        (state.positionMs.toFloat() / state.durationMs).coerceIn(0f, 1f)
    } else {
        0f
    }
    // LinearProgressIndicator 默认直接跳到新值、没有过渡，而位置是每 100ms 采样一次的，
    // 直接喂给它就会一格一格地蹦。这里用官方推荐的进度动画规格补间：
    // 它是基于弹簧的，按距离自适应快慢（固定时长的 tween 会在进度快满时明显变快、快空时变慢），
    // 且 visibilityThreshold 已定成 1/1000，足够细小的进度变化也能推得动。
    val progress by animateFloatAsState(
        targetValue = rawProgress,
        animationSpec = ProgressIndicatorDefaults.ProgressAnimationSpec,
        label = "ttsProgress",
    )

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
