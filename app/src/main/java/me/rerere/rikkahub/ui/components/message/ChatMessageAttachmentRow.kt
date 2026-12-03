package me.rerere.rikkahub.ui.components.message

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastForEach
import coil3.compose.AsyncImage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.File02
import me.rerere.hugeicons.stroke.MusicNote03
import me.rerere.hugeicons.stroke.Video01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.ui.components.ui.ImagePreviewDialog

/**
 * 消息里图片、视频、音频、文档这些附件的展示。
 *
 * 原来每种附件各占一整行（`MessagePartsBlock` 是纵向 `ColumnScope`），几张图就拉得很长。
 * 现在把它们收进一条可以左右滑动的横排里：高度统一 72dp，图片/视频/音频是正方形，
 * 文档是等高圆角矩形（宽度 72~198dp，文件名放不下就省略）。
 *
 * 圆角取 [MaterialTheme.shapes] 里的 large（16dp），与原先 1:1 图片的圆角一致。
 * 滑到头继续往左拖会交给外层的概览页手势，和上游表格/代码块的处理保持一致。
 */

private val TileHeight = 72.dp
private val TileCorner = 16.dp
private val TileGap = 8.dp

// 文档矩形最宽按 2.75 倍高度算
private val DocumentTileMaxWidth = TileHeight * 2.75f

/** 这几种 part 会进入同一条横滑附件行 */
internal fun UIMessagePart.isAttachmentTile(): Boolean =
    this is UIMessagePart.Image ||
        this is UIMessagePart.Video ||
        this is UIMessagePart.Audio ||
        this is UIMessagePart.Document

/** 把连续的附件块从分组结果里识别出来，供横排渲染 */
internal sealed interface AttachmentRowItem {
    /** 一条横滑附件行，内部保持原顺序 */
    data class Row(val parts: List<UIMessagePart>) : AttachmentRowItem

    /** 不是附件的普通块，原样交回给原来的渲染分支 */
    data class Other(val block: MessagePartBlock) : AttachmentRowItem
}

/**
 * 把 [MessagePartBlock] 序列重新整理：相邻的附件 [MessagePartBlock.ContentBlock] 合成一条 [AttachmentRowItem.Row]，
 * 其余块保持原顺序原样返回。纯函数，方便单测。
 */
internal fun List<MessagePartBlock>.groupAttachmentRows(): List<AttachmentRowItem> {
    val result = mutableListOf<AttachmentRowItem>()
    var pending = mutableListOf<UIMessagePart>()

    fun flushAttachments() {
        if (pending.isNotEmpty()) {
            result.add(AttachmentRowItem.Row(pending.toList()))
            pending = mutableListOf()
        }
    }

    fastForEach { block ->
        val part = (block as? MessagePartBlock.ContentBlock)?.part
        if (part != null && part.isAttachmentTile()) {
            pending.add(part)
        } else {
            flushAttachments()
            result.add(AttachmentRowItem.Other(block))
        }
    }
    flushAttachments()
    return result
}

/**
 * 一条横滑的附件行。左对齐起步，放不下就左右滑动查看。
 */
@Composable
internal fun ChatMessageAttachmentRow(
    parts: List<UIMessagePart>,
    onOpenFile: (String) -> Unit,
) {
    // 点开某张图片时从整组图片里定位，和输入框附件区一样支持左右翻看
    val images = remember(parts) { parts.filterIsInstance<UIMessagePart.Image>().map { it.url } }
    var previewIndex by remember { mutableStateOf<Int?>(null) }
    previewIndex?.let { start ->
        ImagePreviewDialog(
            images = images,
            initialPage = start.coerceIn(0, (images.size - 1).coerceAtLeast(0)),
            onDismissRequest = { previewIndex = null },
        )
    }

    Row(
        horizontalArrangement = Arrangement.spacedBy(TileGap),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .height(TileHeight)
            .horizontalScroll(rememberScrollState()),
    ) {
        parts.fastForEach { part ->
            when (part) {
                is UIMessagePart.Image -> {
                    val index = images.indexOf(part.url)
                    AttachmentImageTile(
                        url = part.url,
                        onClick = { if (index >= 0) previewIndex = index },
                    )
                }

                is UIMessagePart.Video -> AttachmentIconTile(
                    icon = HugeIcons.Video01,
                    onClick = { onOpenFile(part.url) },
                )

                is UIMessagePart.Audio -> AttachmentIconTile(
                    icon = HugeIcons.MusicNote03,
                    onClick = { onOpenFile(part.url) },
                )

                is UIMessagePart.Document -> AttachmentDocumentTile(
                    part = part,
                    onClick = { onOpenFile(part.url) },
                )

                else -> Unit
            }
        }
    }
}

/** 图片：正方形，居中裁剪（原图过长时只显示中间部分） */
@Composable
private fun AttachmentImageTile(
    url: String,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(TileCorner),
        modifier = Modifier.size(TileHeight),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        AsyncImage(
            model = url,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/** 视频、音频：正方形，用图标占位 */
@Composable
private fun AttachmentIconTile(
    icon: ImageVector,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(TileCorner),
        modifier = Modifier.size(TileHeight),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(28.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** 文档：等高圆角矩形，宽度随文件名在 72~198dp 之间变化 */
@Composable
private fun AttachmentDocumentTile(
    part: UIMessagePart.Document,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(TileCorner),
        modifier = Modifier
            .height(TileHeight)
            .widthIn(min = TileHeight, max = DocumentTileMaxWidth),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxHeight()
                .widthIn(min = TileHeight, max = DocumentTileMaxWidth)
                .padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // 左侧色块放类型图标，和输入框附件区的小预览块观感一致
            Box(
                modifier = Modifier
                    .size(TileHeight - 16.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                DocumentTypeIcon(mime = part.mime)
            }
            Text(
                text = part.fileName,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier
                    .weight(1f, fill = false)
                    .padding(end = 2.dp),
            )
        }
    }
}

// 文档类型图标：pdf/docx 用项目自带资源，其它用通用文件图标
@Composable
private fun DocumentTypeIcon(mime: String) {
    when (mime) {
        "application/pdf" -> Icon(
            painter = painterResource(R.drawable.pdf),
            contentDescription = null,
            modifier = Modifier.size(26.dp),
        )

        "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> Icon(
            painter = painterResource(R.drawable.docx),
            contentDescription = null,
            modifier = Modifier.size(26.dp),
        )

        else -> Icon(
            imageVector = HugeIcons.File02,
            contentDescription = null,
            modifier = Modifier.size(26.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
