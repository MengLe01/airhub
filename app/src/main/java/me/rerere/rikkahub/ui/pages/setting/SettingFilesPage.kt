package me.rerere.rikkahub.ui.pages.setting

import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.core.net.toUri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridScope
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.launch
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Clean
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.File01
import me.rerere.hugeicons.stroke.FileAudio
import me.rerere.hugeicons.stroke.FileVideo
import me.rerere.hugeicons.stroke.FolderOpen
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.ai.transformers.OcrCache
import me.rerere.rikkahub.data.ai.transformers.OcrCacheListItem
import me.rerere.rikkahub.data.db.entity.ManagedFileEntity
import me.rerere.rikkahub.data.files.FileFolders
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.ui.components.ai.ExtensionEmptyState
import me.rerere.rikkahub.ui.components.message.openLocalFile
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.ImagePreviewDialog
import me.rerere.rikkahub.ui.components.ui.PagerTabs
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.pages.setting.files.CacheDetailSheet
import me.rerere.rikkahub.ui.pages.setting.files.CacheKind
import me.rerere.rikkahub.ui.pages.setting.files.FilesTab
import me.rerere.rikkahub.ui.pages.setting.files.OcrCacheCard
import me.rerere.rikkahub.ui.pages.setting.files.TtsCacheCard
import me.rerere.rikkahub.ui.pages.setting.files.rememberCacheAudioPlayer
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.utils.fileSizeToString
import me.rerere.tts.controller.TtsCacheEntry
import me.rerere.tts.controller.TtsDiskCache
import org.koin.compose.koinInject
import java.io.File
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingFilesPage(
    filesManager: FilesManager = koinInject(),
) {
    val context = LocalContext.current
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val scope = rememberCoroutineScope()
    val toaster = LocalToaster.current

    val ocrCache = remember { OcrCache(context) }
    val ttsCache = remember { TtsDiskCache(context) }
    val audioPlayer = rememberCacheAudioPlayer(context)

    val deletedToast = stringResource(R.string.setting_files_page_deleted_toast)
    val deleteFailedToast = stringResource(R.string.setting_files_page_delete_failed_toast)
    val cleanedToast = stringResource(R.string.setting_files_page_cleaned_toast)
    val cleanFailedToast = stringResource(R.string.setting_files_page_clean_failed_toast)

    // 三个分区用横向分页承载，和备份页一致：可以左右滑动，也可以点上面的胶囊
    val pagerState = rememberPagerState { FilesTab.entries.size }
    // targetPage 在滑动开始时就已经切好，用它驱动扫描可以避免滑到一半才加载
    val selectedTab = FilesTab.entries[pagerState.targetPage]

    var selectedFolder by remember { mutableStateOf(FileFolders.UPLOAD) }
    var pendingDeleteUpload by remember { mutableStateOf<ManagedFileEntity?>(null) }
    var pendingDeleteOcr by remember { mutableStateOf<OcrCacheListItem?>(null) }
    var pendingDeleteTts by remember { mutableStateOf<TtsCacheEntry?>(null) }
    var showCleanSheet by remember { mutableStateOf(false) }
    var selectedCleanRange by remember { mutableStateOf(CleanRange.DAYS_7) }
    var cleanTarget by remember { mutableStateOf(CleanTarget.FOLDER) }
    // 详情面板的当前条目；null 表示不显示
    var detailOcr by remember { mutableStateOf<OcrCacheListItem?>(null) }
    var detailTts by remember { mutableStateOf<TtsCacheEntry?>(null) }

    val files by filesManager.observe(selectedFolder).collectAsState(initial = emptyList())

    var ocrEntries by remember { mutableStateOf<List<OcrCacheListItem>>(emptyList()) }
    var ttsEntries by remember { mutableStateOf<List<TtsCacheEntry>>(emptyList()) }
    // 两个分区的加载状态分开：横向分页会把相邻页一起组合，共用一个标志会让另一页误显示加载中
    var ocrLoading by remember { mutableStateOf(false) }
    var ttsLoading by remember { mutableStateOf(false) }

    // 切到缓存 tab 时才扫描目录：扫描要 stat 每个文件，不必在进页面时就做
    LaunchedEffect(selectedTab) {
        // 换分区时停掉上一个分区的试听，避免声音留在别的 tab 里
        audioPlayer.stop()
        when (selectedTab) {
            FilesTab.OCR -> {
                ocrLoading = true
                ttsCache.removeOrphans()
                ocrEntries = ocrCache.listEntries()
                ocrLoading = false
            }
            FilesTab.TTS -> {
                ttsLoading = true
                ttsCache.removeOrphans()
                ttsEntries = ttsCache.listEntries()
                ttsLoading = false
            }
            FilesTab.UPLOAD -> Unit
        }
    }

    suspend fun reloadCache(tab: FilesTab) {
        when (tab) {
            FilesTab.OCR -> ocrEntries = ocrCache.listEntries()
            FilesTab.TTS -> ttsEntries = ttsCache.listEntries()
            FilesTab.UPLOAD -> Unit
        }
    }

    pendingDeleteUpload?.let { target ->
        ConfirmDeleteDialog(
            title = stringResource(R.string.setting_files_page_delete_file_title),
            message = target.displayName,
            onConfirm = {
                scope.launch {
                    val ok = filesManager.delete(target.id, deleteFromDisk = true)
                    toaster.show(if (ok) deletedToast else deleteFailedToast)
                    pendingDeleteUpload = null
                }
            },
            onDismiss = { pendingDeleteUpload = null },
        )
    }

    pendingDeleteOcr?.let { target ->
        ConfirmDeleteDialog(
            title = stringResource(R.string.setting_files_page_delete_cache_title),
            message = target.entry.text.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty(),
            onConfirm = {
                scope.launch {
                    ocrCache.remove(target.key)
                    reloadCache(FilesTab.OCR)
                    pendingDeleteOcr = null
                }
            },
            onDismiss = { pendingDeleteOcr = null },
        )
    }

    pendingDeleteTts?.let { target ->
        ConfirmDeleteDialog(
            title = stringResource(R.string.setting_files_page_delete_cache_title),
            message = target.text.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty(),
            onConfirm = {
                scope.launch {
                    audioPlayer.stop()
                    ttsCache.remove(target.key)
                    reloadCache(FilesTab.TTS)
                    pendingDeleteTts = null
                }
            },
            onDismiss = { pendingDeleteTts = null },
        )
    }

    if (showCleanSheet) {
        val sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        )
        ModalBottomSheet(
            onDismissRequest = { showCleanSheet = false },
            sheetState = sheetState,
        ) {
            CleanFilesSheet(
                selectedRange = selectedCleanRange,
                allowRangeSelection = cleanTarget == CleanTarget.FOLDER,
                onRangeSelected = { selectedCleanRange = it },
                onClean = {
                    showCleanSheet = false
                    scope.launch {
                        when (cleanTarget) {
                            CleanTarget.FOLDER -> {
                                val ok = selectedCleanRange.days?.let { days ->
                                    filesManager.deleteOlderThan(
                                        folder = selectedFolder,
                                        cutoffMillis = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(days.toLong()),
                                    )
                                } ?: filesManager.deleteAll(selectedFolder)
                                toaster.show(if (ok) cleanedToast else cleanFailedToast)
                            }

                            CleanTarget.OCR -> {
                                ocrCache.clear()
                                reloadCache(FilesTab.OCR)
                                toaster.show(cleanedToast)
                            }

                            CleanTarget.TTS -> {
                                audioPlayer.stop()
                                ttsCache.clear()
                                reloadCache(FilesTab.TTS)
                                toaster.show(cleanedToast)
                            }
                        }
                    }
                },
            )
        }
    }

    // 详情面板：OCR 与 TTS 共用同一个布局，只是顶部区域不同
    detailOcr?.let { item ->
        CacheDetailSheet(
            kind = CacheKind.OCR,
            text = item.entry.text,
            sizeBytes = item.sizeBytes,
            imageFile = resolveSourceFile(context.filesDir, item.entry.relativePath),
            audioFile = null,
            audioKey = null,
            audioPlayer = audioPlayer,
            onDismiss = { detailOcr = null },
        )
    }

    detailTts?.let { item ->
        CacheDetailSheet(
            kind = CacheKind.TTS,
            text = item.text,
            sizeBytes = item.sizeBytes,
            imageFile = null,
            audioFile = item.audioFile,
            audioKey = item.key,
            audioPlayer = audioPlayer,
            onDismiss = { detailTts = null },
        )
    }

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(R.string.setting_files_page_title)) },
                navigationIcon = { BackButton() },
                actions = {
                    val hasContent = when (selectedTab) {
                        FilesTab.UPLOAD -> files.isNotEmpty()
                        FilesTab.OCR -> ocrEntries.isNotEmpty()
                        FilesTab.TTS -> ttsEntries.isNotEmpty()
                    }
                    IconButton(
                        onClick = {
                            cleanTarget = when (selectedTab) {
                                FilesTab.UPLOAD -> CleanTarget.FOLDER
                                FilesTab.OCR -> CleanTarget.OCR
                                FilesTab.TTS -> CleanTarget.TTS
                            }
                            showCleanSheet = true
                        },
                        enabled = hasContent,
                    ) {
                        Icon(
                            imageVector = HugeIcons.Clean,
                            contentDescription = stringResource(R.string.setting_files_page_clean_content_description),
                        )
                    }
                },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors
            )
        },
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = CustomColors.topBarColors.containerColor
    ) { innerPadding ->
        val layoutDirection = LocalLayoutDirection.current
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    top = innerPadding.calculateTopPadding(),
                    start = innerPadding.calculateStartPadding(layoutDirection),
                    end = innerPadding.calculateEndPadding(layoutDirection),
                )
        ) {
            // 和备份页一致的横向分页：可以点胶囊切换，也可以左右滑动
            PagerTabs(
                pagerState = pagerState,
                tabs = FilesTab.entries,
                modifier = Modifier.padding(vertical = 4.dp),
                contentPadding = PaddingValues(horizontal = 16.dp),
            )

            HorizontalPager(
                state = pagerState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) { page ->
                when (FilesTab.entries[page]) {
                    FilesTab.UPLOAD -> UploadTabContent(
                        files = files,
                        filesManager = filesManager,
                        bottomPadding = innerPadding.calculateBottomPadding(),
                        onDelete = { pendingDeleteUpload = it },
                    )

                    FilesTab.OCR -> {
                        CacheTabContent(
                            isEmpty = ocrEntries.isEmpty(),
                            loading = ocrLoading,
                            bottomPadding = innerPadding.calculateBottomPadding(),
                            emptyMessage = stringResource(R.string.setting_files_page_no_ocr_cache),
                        ) {
                            items(ocrEntries, key = { it.key }) { item ->
                                val sourceFile = resolveSourceFile(context.filesDir, item.entry.relativePath)
                                OcrCacheCard(
                                    text = item.entry.text,
                                    sourceFile = sourceFile,
                                    sizeBytes = item.sizeBytes,
                                    // 点图片和点文字都进同一个详情面板：面板本来就会把原图放大显示
                                    onOpenDetail = { detailOcr = item },
                                    onOpenImage = { detailOcr = item },
                                    onDelete = { pendingDeleteOcr = item },
                                )
                            }
                        }
                    }

                    FilesTab.TTS -> {
                        CacheTabContent(
                            isEmpty = ttsEntries.isEmpty(),
                            loading = ttsLoading,
                            bottomPadding = innerPadding.calculateBottomPadding(),
                            emptyMessage = stringResource(R.string.setting_files_page_no_tts_cache),
                        ) {
                            items(ttsEntries, key = { it.key }) { item ->
                                TtsCacheCard(
                                    text = item.text,
                                    sizeBytes = item.sizeBytes,
                                    durationMs = item.durationMs,
                                    isPlaying = audioPlayer.isPlaying(item.key),
                                    onTogglePlay = { audioPlayer.toggle(item.key, item.audioFile) },
                                    onOpenDetail = { detailTts = item },
                                    onDelete = { pendingDeleteTts = item },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private enum class CleanTarget { FOLDER, OCR, TTS }

/** 把相对 `filesDir` 的路径解析成实际文件；不存在（原图被删）时返回 null。 */
private fun resolveSourceFile(filesDir: File, relativePath: String): File? {
    if (relativePath.isBlank()) return null
    val file = File(filesDir, relativePath)
    return file.takeIf { it.isFile }
}

@Composable
private fun ConfirmDeleteDialog(
    title: String,
    message: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Text(
                text = message,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(R.string.setting_files_page_delete_action))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.setting_files_page_cancel_action))
            }
        },
    )
}

@Composable
private fun UploadTabContent(
    files: List<ManagedFileEntity>,
    filesManager: FilesManager,
    bottomPadding: Dp,
    onDelete: (ManagedFileEntity) -> Unit,
) {
    if (files.isEmpty()) {
        ExtensionEmptyState(
            message = stringResource(R.string.setting_files_page_no_files),
            icon = HugeIcons.FolderOpen,
        )
    } else {
        val gridState = rememberLazyStaggeredGridState()
        LazyVerticalStaggeredGrid(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                top = 8.dp,
                end = 16.dp,
                bottom = bottomPadding + 16.dp,
            ),
            verticalItemSpacing = 8.dp,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            state = gridState,
            columns = StaggeredGridCells.Fixed(2)
        ) {
            items(files, key = { it.id }) { file ->
                FileItem(
                    file = file,
                    fileOnDisk = filesManager.getFile(file),
                    onDelete = { onDelete(file) },
                )
            }
        }
    }
}

@Composable
private fun CacheTabContent(
    isEmpty: Boolean,
    loading: Boolean,
    bottomPadding: Dp,
    emptyMessage: String,
    content: LazyStaggeredGridScope.() -> Unit,
) {
    when {
        loading -> Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            CircularProgressIndicator()
        }

        isEmpty -> ExtensionEmptyState(
            message = emptyMessage,
            icon = HugeIcons.FolderOpen,
        )

        else -> {
            val gridState = rememberLazyStaggeredGridState()
            LazyVerticalStaggeredGrid(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    top = 8.dp,
                    end = 16.dp,
                    bottom = bottomPadding + 16.dp,
                ),
                verticalItemSpacing = 8.dp,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                state = gridState,
                columns = StaggeredGridCells.Fixed(2),
                content = content,
            )
        }
    }
}

private enum class CleanRange(val days: Int?) {
    DAYS_7(7),
    DAYS_14(14),
    DAYS_30(30),
    ALL(null),
}

@Composable
private fun CleanFilesSheet(
    selectedRange: CleanRange,
    allowRangeSelection: Boolean,
    onRangeSelected: (CleanRange) -> Unit,
    onClean: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp)
            .padding(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.setting_files_page_clean_title),
                style = MaterialTheme.typography.headlineSmall,
            )
            Text(
                text = stringResource(
                    if (allowRangeSelection) {
                        R.string.setting_files_page_clean_range_description
                    } else {
                        R.string.setting_files_page_clean_cache_description
                    }
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (allowRangeSelection) {
            CardGroup(modifier = Modifier.selectableGroup()) {
                CleanRange.entries.forEach { range ->
                    val selected = selectedRange == range
                    item(
                        onClick = { onRangeSelected(range) },
                        modifier = Modifier.semantics {
                            role = Role.RadioButton
                            this.selected = selected
                        },
                        headlineContent = {
                            Text(
                                range.days?.let {
                                    stringResource(R.string.setting_files_page_clean_older_than_days, it)
                                } ?: stringResource(R.string.setting_files_page_clean_all)
                            )
                        },
                        // 点整行选中，单选圈自己不接收点击
                        leadingContent = { RadioButton(selected = selected, onClick = null) },
                    )
                }
            }
        }

        Button(
            onClick = onClean,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.error,
                contentColor = MaterialTheme.colorScheme.onError,
            ),
        ) {
            Icon(
                imageVector = HugeIcons.Clean,
                contentDescription = null,
                modifier = Modifier.size(ButtonDefaults.IconSize),
            )
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text(stringResource(R.string.setting_files_page_clean_action))
        }
    }
}

private val FileItemCorner = 20.dp
private val FileItemPreviewInset = 4.dp

@Composable
private fun FileItem(
    file: ManagedFileEntity,
    fileOnDisk: File,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    val toaster = LocalToaster.current
    val fileMissingToast = stringResource(R.string.setting_files_page_file_missing)
    // 图片点开用和聊天页一致的放大预览，其余类型交给系统打开
    var previewing by remember { mutableStateOf(false) }
    if (previewing) {
        ImagePreviewDialog(
            images = listOf(fileOnDisk.toUri().toString()),
            onDismissRequest = { previewing = false },
        )
    }

    val openFile: () -> Unit = {
        if (!fileOnDisk.exists()) {
            // 数据库还有记录但文件已不在磁盘上，给个明确提示而不是静默无反应
            toaster.show(fileMissingToast)
        } else if (file.mimeType.startsWith("image/")) {
            previewing = true
        } else {
            context.openLocalFile(fileOnDisk.toUri().toString())
        }
    }

    Surface(
        onClick = openFile,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(FileItemCorner),
        color = CustomColors.listItemColors.containerColor,
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(4f / 3f)
                    .padding(FileItemPreviewInset)
                    // 预览图内缩一圈，圆角跟着减小，和卡片外沿保持同心
                    .clip(RoundedCornerShape(FileItemCorner - FileItemPreviewInset))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            ) {
                if (file.mimeType.startsWith("image/")) {
                    AsyncImage(
                        model = fileOnDisk,
                        contentDescription = file.displayName,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .size(64.dp)
                            .background(
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                shape = MaterialShapes.Cookie9Sided.toShape(),
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = when {
                                file.mimeType.startsWith("video/") -> HugeIcons.FileVideo
                                file.mimeType.startsWith("audio/") -> HugeIcons.FileAudio
                                else -> HugeIcons.File01
                            },
                            contentDescription = null,
                            modifier = Modifier.size(28.dp),
                            tint = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                }

                // 带底色的按钮，叠在图片上也看得清
                FilledTonalIconButton(
                    onClick = onDelete,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(4.dp)
                ) {
                    Icon(
                        imageVector = HugeIcons.Delete01,
                        contentDescription = stringResource(R.string.setting_files_page_delete_content_description),
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, top = 6.dp, end = 12.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = file.displayName,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${file.mimeType} · ${file.sizeBytes.fileSizeToString()}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
