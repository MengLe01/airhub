package me.rerere.rikkahub.ui.pages.assistant.detail

import android.Manifest
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.ui.toast.ToastType
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Calendar03
import me.rerere.hugeicons.stroke.ChartLineData01
import me.rerere.hugeicons.stroke.ClipboardPaste
import me.rerere.hugeicons.stroke.Clock01
import me.rerere.hugeicons.stroke.JavaScript
import me.rerere.hugeicons.stroke.MessageQuestion
import me.rerere.hugeicons.stroke.SmartPhone01
import me.rerere.hugeicons.stroke.Tap01
import me.rerere.hugeicons.stroke.VolumeHigh
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.ai.tools.local.LocalToolOption
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.phoneuse.PhoneUseManager
import me.rerere.rikkahub.phoneuse.isPhoneUseCheckedInSystem
import me.rerere.rikkahub.phoneuse.isFloatingChatWindowOn
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.CardGroupScope
import me.rerere.rikkahub.ui.components.ui.permission.PermissionInfo
import me.rerere.rikkahub.ui.components.ui.permission.PermissionManager
import me.rerere.rikkahub.ui.components.ui.permission.rememberPermissionState
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.utils.hasUsageStatsPermission
import me.rerere.rikkahub.utils.openAccessibilitySettings
import me.rerere.rikkahub.utils.openUsageAccessSettings
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject
import org.koin.core.parameter.parametersOf

@Composable
fun AssistantLocalToolPage(id: String) {
    val vm: AssistantDetailVM = koinViewModel(
        parameters = {
            parametersOf(id)
        }
    )
    val assistant by vm.assistant.collectAsStateWithLifecycle()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = {
                    Text(stringResource(R.string.assistant_page_tab_local_tools))
                },
                navigationIcon = {
                    BackButton()
                },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = CustomColors.topBarColors.containerColor,
    ) { innerPadding ->
        AssistantLocalToolContent(
            innerPadding = innerPadding,
            assistant = assistant,
            onUpdate = { vm.update(it) }
        )
    }
}

// 本地工具清单：设置页与加号面板紧凑模式共用，避免两处各维护一份图标和文案
private data class LocalToolSpec(
    val option: LocalToolOption,
    val icon: ImageVector,
    @param:StringRes val title: Int,
    @param:StringRes val description: Int,
)

private val localToolSpecs: List<LocalToolSpec> = buildList {
    add(LocalToolSpec(LocalToolOption.JavascriptEngine, HugeIcons.JavaScript, R.string.assistant_page_local_tools_javascript_engine_title, R.string.assistant_page_local_tools_javascript_engine_desc))
    add(LocalToolSpec(LocalToolOption.TimeInfo, HugeIcons.Clock01, R.string.assistant_page_local_tools_time_info_title, R.string.assistant_page_local_tools_time_info_desc))
    add(LocalToolSpec(LocalToolOption.Clipboard, HugeIcons.ClipboardPaste, R.string.assistant_page_local_tools_clipboard_title, R.string.assistant_page_local_tools_clipboard_desc))
    add(LocalToolSpec(LocalToolOption.Tts, HugeIcons.VolumeHigh, R.string.assistant_page_local_tools_tts_title, R.string.assistant_page_local_tools_tts_desc))
    add(LocalToolSpec(LocalToolOption.AskUser, HugeIcons.MessageQuestion, R.string.assistant_page_local_tools_ask_user_title, R.string.assistant_page_local_tools_ask_user_desc))
    add(LocalToolSpec(LocalToolOption.ScreenTime, HugeIcons.SmartPhone01, R.string.assistant_page_local_tools_screen_time_title, R.string.assistant_page_local_tools_screen_time_desc))
    add(LocalToolSpec(LocalToolOption.Calendar, HugeIcons.Calendar03, R.string.assistant_page_local_tools_calendar_title, R.string.assistant_page_local_tools_calendar_desc))
    add(LocalToolSpec(LocalToolOption.ChartDisplay, HugeIcons.ChartLineData01, R.string.assistant_page_local_tools_chart_display_title, R.string.assistant_page_local_tools_chart_display_desc))
    // 只有 github 渠道的 Android 11 及以上才有
    if (PhoneUseManager.isSupported) {
        add(LocalToolSpec(LocalToolOption.PhoneUse, HugeIcons.Tap01, R.string.assistant_page_local_tools_phone_use_title, R.string.assistant_page_local_tools_phone_use_desc))
    }
}

@Composable
internal fun AssistantLocalToolContent(
    assistant: Assistant,
    onUpdate: (Assistant) -> Unit,
    modifier: Modifier = Modifier,
    innerPadding: PaddingValues = PaddingValues(0.dp),
    // 水平内边距交给调用方控制：设置页用默认 16dp；嵌进加号 sheet 时与其它子页一样由外层统一加，这里传 0
    horizontalPadding: Dp = 16.dp,
    // 紧凑模式：只显示「图标 + 名称 + 开关」一行、不显示介绍，行高与扩展面板里的模式注入一致
    compact: Boolean = false,
    // 需要跳转到系统设置前先收起承载它的弹窗（底部 sheet 里复用时由调用方提供）
    onNavigateAway: () -> Unit = {},
) {
    val context = LocalContext.current
    val toaster = LocalToaster.current
    val navController = LocalNavController.current
    val settingsStore: SettingsStore = koinInject()
    val phoneUseManager: PhoneUseManager = koinInject()
    val phoneUseServiceOn = phoneUseManager.controller.collectAsStateWithLifecycle().value != null
    // 系统设置里勾选着但服务没连上：被系统停掉了，要关掉重开。从系统设置回来时重新读
    var phoneUseCheckedInSystem by remember { mutableStateOf(isPhoneUseCheckedInSystem(context)) }
    LifecycleResumeEffect(Unit) {
        phoneUseCheckedInSystem = isPhoneUseCheckedInSystem(context)
        onPauseOrDispose {}
    }
    val phoneUseServiceStopped = !phoneUseServiceOn && phoneUseCheckedInSystem
    val permissionRequiredText =
        stringResource(R.string.assistant_page_local_tools_screen_time_permission_required)
    val floatingWindowRequiredText =
        stringResource(R.string.assistant_page_local_tools_phone_use_floating_window_required)
    val enableServiceText = stringResource(R.string.assistant_page_local_tools_phone_use_enable_service)
    val restartServiceText = stringResource(R.string.assistant_page_local_tools_phone_use_restart_service)

    val calendarPermissionState = rememberPermissionState(
        permissions = setOf(
            PermissionInfo(
                permission = Manifest.permission.READ_CALENDAR,
                displayName = { Text(stringResource(R.string.permission_calendar_read)) },
                usage = { Text(stringResource(R.string.permission_calendar_read_desc)) },
                required = true
            ),
            PermissionInfo(
                permission = Manifest.permission.WRITE_CALENDAR,
                displayName = { Text(stringResource(R.string.permission_calendar_write)) },
                usage = { Text(stringResource(R.string.permission_calendar_write_desc)) },
                required = true
            ),
        )
    )
    PermissionManager(permissionState = calendarPermissionState)

    fun toggleLocalTool(option: LocalToolOption, enabled: Boolean) {
        // 没有悬浮窗就看不到 AI 在做什么、也不方便随时停下，先去把它打开，这次不开启工具
        if (enabled && option == LocalToolOption.PhoneUse &&
            !isFloatingChatWindowOn(context, settingsStore.settingsFlow.value)
        ) {
            toaster.show(message = floatingWindowRequiredText, type = ToastType.Warning)
            onNavigateAway()
            navController.navigate(Screen.SettingPreferencesNotification)
            return
        }
        // 无障碍服务还没开时带用户去系统设置，开关照常打开，开完服务就能用
        if (enabled && option == LocalToolOption.PhoneUse && !phoneUseServiceOn) {
            toaster.show(
                message = if (phoneUseServiceStopped) restartServiceText else enableServiceText,
                type = ToastType.Warning,
            )
            context.openAccessibilitySettings()
        }
        if (enabled && option == LocalToolOption.ScreenTime && !context.hasUsageStatsPermission()) {
            toaster.show(message = permissionRequiredText, type = ToastType.Warning)
            context.openUsageAccessSettings()
        }
        if (enabled && option == LocalToolOption.Calendar && !calendarPermissionState.allPermissionsGranted) {
            calendarPermissionState.requestPermissions()
            return
        }
        val newLocalTools = if (enabled) {
            assistant.localTools + option
        } else {
            assistant.localTools - option
        }
        onUpdate(assistant.copy(localTools = newLocalTools))
    }

    fun CardGroupScope.toolItem(
        spec: LocalToolSpec,
        extraDescription: (@Composable ColumnScope.() -> Unit)? = null,
    ) {
        val checked = assistant.localTools.contains(spec.option)
        switchItem(
            checked = checked,
            onCheckedChange = { toggleLocalTool(spec.option, it) },
            leadingContent = {
                // 图标底色跟着开关状态变化
                CardGroupIcon(
                    icon = spec.icon,
                    containerColor = if (checked) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                    contentColor = if (checked) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            },
            supportingContent = {
                Column {
                    Text(stringResource(spec.description))
                    extraDescription?.invoke(this)
                }
            },
            headlineContent = { Text(stringResource(spec.title)) },
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(innerPadding)
            .consumeWindowInsets(innerPadding)
            .imePadding()
            .verticalScroll(rememberScrollState())
            // innerPadding / imePadding 已在上面统一处理，这里只留水平内边距与底部留白
            .padding(horizontal = horizontalPadding)
            .padding(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (compact) {
            // 与主面板、「模式注入」用同一个 SegmentedListItem，单行高度保持一致
            Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
                localToolSpecs.forEachIndexed { index, spec ->
                    val checked = assistant.localTools.contains(spec.option)
                    SegmentedListItem(
                        checked = checked,
                        onCheckedChange = { toggleLocalTool(spec.option, it) },
                        shapes = ListItemDefaults.segmentedShapes(index = index, count = localToolSpecs.size),
                        colors = ListItemDefaults.segmentedColors(),
                        leadingContent = { Icon(spec.icon, contentDescription = null) },
                        trailingContent = { Switch(checked = checked, onCheckedChange = null) },
                    ) {
                        Text(stringResource(spec.title))
                    }
                }
            }
        } else {
            CardGroup {
                localToolSpecs.forEach { spec ->
                    if (spec.option == LocalToolOption.PhoneUse) {
                        // Phone Use 的描述里还要说明无障碍服务的运行状态
                        toolItem(spec) {
                            if (LocalToolOption.PhoneUse in assistant.localTools && !phoneUseServiceOn) {
                                Text(
                                    text = stringResource(
                                        if (phoneUseServiceStopped) {
                                            R.string.assistant_page_local_tools_phone_use_service_stopped
                                        } else {
                                            R.string.assistant_page_local_tools_phone_use_service_off
                                        }
                                    ),
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    } else {
                        toolItem(spec)
                    }
                }
            }
        }
    }
}
