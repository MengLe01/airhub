package me.rerere.rikkahub.ui.pages.setting.files

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ScanText
import me.rerere.hugeicons.stroke.Upload02
import me.rerere.hugeicons.stroke.VolumeHigh
import me.rerere.rikkahub.R
import me.rerere.rikkahub.ui.components.ui.PagerTab

/**
 * 文件管理页的三个分区。
 *
 * 上传是用户主动保存到 `filesDir` 的真实文件（会进备份）；
 * OCR 与 TTS 是 `cacheDir` 下的派生数据（不进备份，删了会重跑）。
 *
 * 实现 [PagerTab] 是为了能用项目统一的横向分页切换（和备份页一致，可左右滑动）。
 * 因为 [PagerTab] 是 internal，这里也只能是 internal。
 */
internal enum class FilesTab(
    override val icon: ImageVector,
    private val labelRes: Int,
) : PagerTab {
    // 图标与设置里对应功能的入口保持一致：OCR 模型用扫描文字，文字转语音用喇叭
    UPLOAD(HugeIcons.Upload02, R.string.setting_files_page_folder_upload),
    OCR(HugeIcons.ScanText, R.string.setting_files_page_folder_ocr),
    TTS(HugeIcons.VolumeHigh, R.string.setting_files_page_folder_tts);

    override val label: String
        @Composable get() = stringResource(labelRes)
}

/** 详情面板要展示的缓存类型。 */
internal enum class CacheKind {
    OCR,
    TTS,
}
