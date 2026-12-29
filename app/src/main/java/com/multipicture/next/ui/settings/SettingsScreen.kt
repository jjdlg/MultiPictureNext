package com.multipicture.next.ui.settings

import android.content.Context
import android.content.Intent
import android.graphics.ImageDecoder
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.ArrayRes
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import com.multipicture.next.BuildConfig
import com.multipicture.next.R
import com.multipicture.next.data.FolderScanner
import com.multipicture.next.data.WallpaperPrefs
import com.multipicture.next.data.TransitionMode
import com.multipicture.next.util.StorageAccess
import com.multipicture.next.util.WallpaperLauncher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.glass.GlassNavigationBar
import top.yukonga.miuix.kmp.glass.GlassNavigationItem
import top.yukonga.miuix.kmp.glass.GlassTopAppBar
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.HomeScreen
import top.yukonga.miuix.kmp.icon.symbol.Image
import top.yukonga.miuix.kmp.icon.symbol.Ok
import top.yukonga.miuix.kmp.icon.symbol.Replace
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import java.io.File
import java.text.NumberFormat

/** 液态玻璃开关：设备不支持 RuntimeShader 时自动退化为不透明表面。 */
private const val GLASS_ENABLED = true

/** 设置页外观偏好（仅界面使用；默认值 / 缩放比例 / 卡片透明度在 [WallpaperPrefs] 中）。 */
private class AppearanceState(context: Context) {
    private val prefs = WallpaperPrefs.prefs(context)
    var pageScaleIndex by mutableIntStateOf(
        prefs.getInt(WallpaperPrefs.KEY_UI_PAGE_SCALE, WallpaperPrefs.DEFAULT_UI_PAGE_SCALE)
            .coerceIn(0, WallpaperPrefs.UI_PAGE_SCALES.lastIndex),
    )
    var cardStyleIndex by mutableIntStateOf(
        prefs.getInt(WallpaperPrefs.KEY_UI_CARD_STYLE, WallpaperPrefs.DEFAULT_UI_CARD_STYLE)
            .coerceIn(0, WallpaperPrefs.UI_CARD_ALPHAS.lastIndex),
    )
    var glassBars by mutableStateOf(
        prefs.getBoolean(WallpaperPrefs.KEY_UI_GLASS_BARS, WallpaperPrefs.DEFAULT_UI_GLASS_BARS),
    )
    var backgroundUri by mutableStateOf(prefs.getString(WallpaperPrefs.KEY_UI_BG_IMAGE, null))
    var bgScrimIndex by mutableIntStateOf(
        prefs.getInt(WallpaperPrefs.KEY_UI_BG_SCRIM, WallpaperPrefs.DEFAULT_UI_BG_SCRIM)
            .coerceIn(0, WallpaperPrefs.UI_BG_SCRIMS.lastIndex),
    )

    val pageScale: Float get() = WallpaperPrefs.UI_PAGE_SCALES[pageScaleIndex]
    val cardAlpha: Float get() = WallpaperPrefs.UI_CARD_ALPHAS[cardStyleIndex]
    val bgScrimAlpha: Float get() = WallpaperPrefs.UI_BG_SCRIMS[bgScrimIndex]

    fun changePageScale(index: Int) {
        pageScaleIndex = index
        prefs.edit { putInt(WallpaperPrefs.KEY_UI_PAGE_SCALE, index) }
    }

    fun changeCardStyle(index: Int) {
        cardStyleIndex = index
        prefs.edit { putInt(WallpaperPrefs.KEY_UI_CARD_STYLE, index) }
    }

    fun changeGlassBars(enabled: Boolean) {
        glassBars = enabled
        prefs.edit { putBoolean(WallpaperPrefs.KEY_UI_GLASS_BARS, enabled) }
    }

    fun changeBgScrim(index: Int) {
        bgScrimIndex = index
        prefs.edit { putInt(WallpaperPrefs.KEY_UI_BG_SCRIM, index) }
    }

    fun changeBackgroundUri(uri: String?) {
        backgroundUri = uri
        prefs.edit {
            if (uri == null) remove(WallpaperPrefs.KEY_UI_BG_IMAGE) else putString(WallpaperPrefs.KEY_UI_BG_IMAGE, uri)
        }
    }
}

/** 页面内容层 backdrop：玻璃下拉 / 弹窗也采样同一份模糊结果。 */
private val LocalPageBackdrop = staticCompositionLocalOf<Backdrop?> { null }

/** 卡片透明度（1 = 实色；半透明 / 通透时透出应用背景图）。 */
private val LocalCardAlpha = compositionLocalOf { 1f }

/**
 * 内容层采样器：内容容器挂 [layerBackdrop]，顶栏与悬浮底栏通过 miuix-glass 组件采样它的
 * 模糊结果。运行时不支持 RuntimeShader 时返回 null，组件退化为普通表面。
 */
@Composable
private fun rememberGlassBackdrop(): LayerBackdrop? {
    if (!GLASS_ENABLED || !isRuntimeShaderSupported()) return null
    val surface = MiuixTheme.colorScheme.surface
    return rememberLayerBackdrop(backgroundColor = surface)
}

/** 底部导航的三个页面：概览 / 显示 / 切换。 */
private enum class SettingsTab(@StringRes val label: Int, @StringRes val largeTitle: Int) {
    OVERVIEW(R.string.tab_overview, R.string.page_overview_title),
    DISPLAY(R.string.tab_display, R.string.page_display_title),
    SWITCH(R.string.tab_switch, R.string.page_switch_title),
}

/**
 * Miuix 设置主界面（HyperOS 风格三段式）。
 *
 * 结构：`Scaffold(topBar = GlassTopAppBar, bottomBar = GlassNavigationBar)`，
 * 内容按 Tab 拆成三条较短的 `LazyColumn`，每页只放 2～3 组设置，避免单页无限下拉；
 * 内容区通过 `innerPadding` 自动避让顶栏与底部悬浮胶囊导航（Miuix Scaffold 的 bottom padding
 * 已等于 bottomBar 的整体高度，所以这里不再叠加 navigationBars 高度）。
 *
 * @param resumeTick Activity 每次 onResume 自增，用于在从系统设置页返回后刷新权限 / 壁纸状态。
 */
@Composable
fun SettingsScreen(resumeTick: Int) {
    val context = LocalContext.current
    val scrollBehavior = MiuixScrollBehavior()
    val backdrop = rememberGlassBackdrop()
    val prefs = remember { WallpaperPrefs.prefs(context) }
    val appearance = remember { AppearanceState(context) }
    val background = produceState<ImageBitmap?>(initialValue = null, appearance.backgroundUri) {
        value = withContext(Dispatchers.IO) { loadAppBackground(context, appearance.backgroundUri) }
    }.value
    val glassBars = appearance.glassBars
    val effectiveBackdrop: Backdrop? = if (glassBars) backdrop else null

    var permissionRefresh by remember { mutableIntStateOf(0) }
    var folderRefresh by remember { mutableIntStateOf(0) }
    var lockFolderRefresh by remember { mutableIntStateOf(0) }
    val storageLevel = remember(resumeTick, permissionRefresh) { StorageAccess.level(context) }
    val wallpaperActive = remember(resumeTick) { WallpaperLauncher.isActive(context) }

    val mediaPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { permissionRefresh++ }

    var tabIndex by rememberSaveable { mutableIntStateOf(0) }
    // 切换 Tab 时列表本身会回到顶部，顶栏的折叠状态也要同步复位，否则会一直停在收起的小标题。
    LaunchedEffect(tabIndex) {
        scrollBehavior.state.heightOffset = 0f
        scrollBehavior.state.contentOffset = 0f
        scrollBehavior.state.overscrollOffset = 0f
    }
    // 应用内文件夹选择器显示状态：null=不显示，false=主图源，true=锁屏图源
    var showFolderPicker by remember { mutableStateOf<Boolean?>(null) }

    // 概览卡片统计：默认直接读服务/上次统计缓存的张数，**不再每次进页面都全库扫一遍**；
    // 需要最新数字时由用户点「重新统计图片数量」触发一次流式统计，结果写回缓存。
    val mainFolder = prefs.getString(WallpaperPrefs.KEY_FOLDER_PATH, null)
        ?: prefs.getString(WallpaperPrefs.KEY_FOLDER_URI, null)
    var manualScanTick by rememberSaveable { mutableIntStateOf(0) }
    var indexedCount by remember(mainFolder, folderRefresh) {
        mutableIntStateOf(if (mainFolder == null) 0 else prefs.getInt(WallpaperPrefs.KEY_INDEXED_COUNT, -1))
    }
    var indexedAt by remember(mainFolder, folderRefresh) {
        mutableLongStateOf(prefs.getLong(WallpaperPrefs.KEY_INDEXED_AT, 0L))
    }
    var scanning by remember(mainFolder, folderRefresh) { mutableStateOf(false) }
    LaunchedEffect(manualScanTick) {
        if (manualScanTick == 0 || mainFolder == null) return@LaunchedEffect
        scanning = true
        indexedCount = -1
        var seen = 0
        val recursive = prefs.getBoolean(WallpaperPrefs.KEY_RECURSIVE, WallpaperPrefs.DEFAULT_RECURSIVE)
        withContext(Dispatchers.IO) {
            FolderScanner.countStreaming(
                context = context,
                folderUri = prefs.getString(WallpaperPrefs.KEY_FOLDER_URI, null)?.let { android.net.Uri.parse(it) },
                folderPath = prefs.getString(WallpaperPrefs.KEY_FOLDER_PATH, null),
                recursive = recursive,
                isCancelled = { false },
                onProgress = { seen = it },
            )
        }
        val now = System.currentTimeMillis()
        indexedCount = seen
        indexedAt = now
        scanning = false
        prefs.edit {
            putInt(WallpaperPrefs.KEY_INDEXED_COUNT, seen)
            putLong(WallpaperPrefs.KEY_INDEXED_AT, now)
        }
    }

    val systemDensity = LocalDensity.current
    val density = remember(systemDensity, appearance.pageScale) {
        Density(systemDensity.density * appearance.pageScale, systemDensity.fontScale)
    }
    val scheme = MiuixTheme.colorScheme
    CompositionLocalProvider(
        LocalDensity provides density,
        LocalCardAlpha provides appearance.cardAlpha,
        LocalPageBackdrop provides effectiveBackdrop,
    ) {
    Box(modifier = Modifier.fillMaxSize().background(scheme.surface)) {
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                val tab = SettingsTab.entries[tabIndex]
                GlassTopAppBar(
                    title = stringResource(tab.label),
                    largeTitle = stringResource(tab.largeTitle),
                    scrollBehavior = scrollBehavior,
                    backdrop = effectiveBackdrop,
                    progressiveBlur = glassBars,
                )
            },
            bottomBar = {
                val navItems = SettingsTab.entries.map { tab ->
                    val label = stringResource(tab.label)
                    GlassNavigationItem(
                        icon = tabIcon(tab),
                        label = label,
                        contentDescription = label,
                    )
                }
                // 悬浮底栏保持紧凑胶囊（约旧版 3×66dp 内容宽度），不铺满整屏
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    GlassNavigationBar(
                        items = navItems,
                        selectedIndex = tabIndex,
                        onSelect = { tabIndex = it },
                        backdrop = effectiveBackdrop,
                        modifier = Modifier.width(240.dp),
                    )
                }
            },
        ) { innerPadding ->
            val contentPadding = PaddingValues(
                top = innerPadding.calculateTopPadding(),
                bottom = innerPadding.calculateBottomPadding(),
            )
            val scrollConnection = scrollBehavior.nestedScrollConnection
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (backdrop != null) Modifier.layerBackdrop(backdrop) else Modifier),
            ) {
                // 应用背景图画在内容层内部：玻璃顶栏 / 底栏采样 backdrop 时连背景图一起模糊。
                // 默认不叠整屏遮罩：卡片自带底色负责可读性，背景图保持原色；
                // 需要时可选用「背景遮罩」叠加主题色蒙层。
                if (background != null) {
                    Image(
                        bitmap = background,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                    val scrim = appearance.bgScrimAlpha
                    if (scrim > 0f) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(scheme.surface.copy(alpha = scrim)),
                        )
                    }
                }
            when (SettingsTab.entries[tabIndex]) {
                SettingsTab.OVERVIEW -> OverviewTab(
                    contentPadding = contentPadding,
                    scrollConnection = scrollConnection,
                    active = wallpaperActive,
                    indexedCount = indexedCount,
                    indexedAt = indexedAt,
                    scanning = scanning,
                    onManualScan = { manualScanTick++ },
                    storageLevel = storageLevel,
                    resumeTick = resumeTick,
                    permissionRefresh = permissionRefresh,
                    folderRefresh = folderRefresh,
                    onPickFolder = { showFolderPicker = false },
                    onRequestAllFiles = {
                        if (StorageAccess.usesAllFilesSettings) {
                            if (!StorageAccess.openAllFilesSettings(context)) {
                                context.toast(R.string.toast_settings_unavailable)
                            }
                        } else {
                            mediaPermissionLauncher.launch(StorageAccess.mediaPermission)
                        }
                    },
                    onRequestMediaOnly = { mediaPermissionLauncher.launch(StorageAccess.mediaPermission) },
                )

                SettingsTab.DISPLAY -> DisplayTab(
                    contentPadding = contentPadding,
                    scrollConnection = scrollConnection,
                    appearance = appearance,
                )

                SettingsTab.SWITCH -> SwitchTab(
                    contentPadding = contentPadding,
                    scrollConnection = scrollConnection,
                    lockFolderRefresh = lockFolderRefresh + resumeTick * 1000,
                    onPickLockFolder = { showFolderPicker = true },
                )
            }
            }
        }

        // ---- 应用内文件夹选择器（全屏叠加）----
        val pickerLock = showFolderPicker
        if (pickerLock != null) {
            val currentPath = if (pickerLock) {
                prefs.getString(WallpaperPrefs.KEY_LOCK_FOLDER_PATH, null)
            } else {
                prefs.getString(WallpaperPrefs.KEY_FOLDER_PATH, null)
            }
            FolderPickerScreen(
                initialPath = currentPath,
                onConfirm = { dir: File ->
                    WallpaperPrefs.saveFolder(context, dir.absolutePath, pickerLock)
                    if (pickerLock) lockFolderRefresh++ else folderRefresh++
                    showFolderPicker = null
                },
                onDismiss = { showFolderPicker = null },
            )
        }
    }
    }
}

// ============================ 页面骨架 ============================

/**
 * 统一的设置页骨架：`LazyColumn` + 末尾 16dp 呼吸留白。
 *
 * 顶部避让做成第一个 item（参考 HyperTweak AppPage 的做法）：列表滚动时内容会钻到玻璃顶栏下方，
 * 顶栏的 backdrop 才有内容可采样，液态玻璃和渐进模糊才会真正透出滚动的内容；
 * 底栏高度仍交给 contentPadding，最后一项不会被胶囊导航遮住。
 */
@Composable
private fun SettingsPage(
    contentPadding: PaddingValues,
    scrollConnection: NestedScrollConnection,
    content: LazyListScope.() -> Unit,
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .overScrollVertical()
            .nestedScroll(scrollConnection),
        contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding()),
        overscrollEffect = null,
    ) {
        item { Spacer(Modifier.height(contentPadding.calculateTopPadding() + 8.dp)) }
        content()
        item { Spacer(Modifier.height(16.dp)) }
    }
}

// ============================ 概览 ============================

@Composable
private fun OverviewTab(
    contentPadding: PaddingValues,
    scrollConnection: NestedScrollConnection,
    active: Boolean,
    indexedCount: Int,
    indexedAt: Long,
    scanning: Boolean,
    onManualScan: () -> Unit,
    storageLevel: StorageAccess.Level,
    resumeTick: Int,
    permissionRefresh: Int,
    folderRefresh: Int,
    onPickFolder: () -> Unit,
    onRequestAllFiles: () -> Unit,
    onRequestMediaOnly: () -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember { WallpaperPrefs.prefs(context) }
    val intervalEntries = stringArrayResource(R.array.interval_entries)
    val intervalIndex = remember(resumeTick) {
        prefs.getInt(WallpaperPrefs.KEY_INTERVAL, WallpaperPrefs.DEFAULT_INTERVAL)
    }
    val intervalText = if (WallpaperPrefs.intervalMsOf(intervalIndex) <= 0L) {
        stringResource(R.string.card_stat_interval_off)
    } else {
        stringResource(
            R.string.card_stat_interval,
            intervalEntries.getOrNull(intervalIndex).orEmpty(),
        )
    }
    val lockIndependent = remember(resumeTick) {
        prefs.getBoolean(WallpaperPrefs.KEY_LOCK_ENABLED, WallpaperPrefs.DEFAULT_LOCK_ENABLED)
    }
    // 分区索引运行态：服务把它们写进偏好，这里每秒读一次，展示「分区 7/24 · 本区 321/17,482 · 58 分后轮换」
    val shardStatus by rememberShardStatus(resumeTick)
    // 运行态诊断：上次切图距今多久。定时器若被系统冻住，这个数字会一直涨，便于判断「到底有没有在切」
    val lastSwitchWall by rememberLastSwitchWall(resumeTick)
    val autoFires by rememberAutoFires(resumeTick)
    val switchLine = if (lastSwitchWall <= 0L) {
        null
    } else {
        val ago = (System.currentTimeMillis() - lastSwitchWall).coerceAtLeast(0L)
        stringResource(R.string.card_switch_line, formatElapsed(ago), autoFires)
    }
    val shardLine = shardStatus?.let { st ->
        if (st.nextAtMs <= 0L || st.size <= 0) {
            null
        } else {
            val remaining = formatShardRemaining(st.nextAtMs - System.currentTimeMillis())
            stringResource(
                R.string.card_shard_line,
                st.index + 1,
                st.count,
                NumberFormat.getIntegerInstance().format(st.position.toLong()),
                NumberFormat.getIntegerInstance().format(st.size.toLong()),
                remaining,
            )
        }
    }
    val indexedText = when {
        indexedCount < 0 -> stringResource(R.string.card_stat_indexed_scanning)
        indexedCount == 0 -> stringResource(R.string.card_stat_indexed_empty)
        else -> stringResource(
            R.string.card_stat_indexed,
            NumberFormat.getIntegerInstance().format(indexedCount.toLong()),
        )
    }

    SettingsPage(contentPadding, scrollConnection) {
        item {
            StatusBanner(
                active = active,
                indexedText = indexedText,
                intervalText = intervalText,
                lockText = stringResource(
                    if (lockIndependent) R.string.card_stat_lock_on else R.string.card_stat_lock_off,
                ),
                shardLine = shardLine,
                switchLine = switchLine,
                onApply = {
                    if (!WallpaperLauncher.open(context)) {
                        context.toast(R.string.toast_wallpaper_picker_unavailable)
                    }
                },
            )
        }

        item { SmallTitle(text = stringResource(R.string.group_source)) }
        item {
            SettingsCard {
                FolderPreference(
                    refreshKey = folderRefresh + resumeTick * 1000 + permissionRefresh * 7,
                    lock = false,
                    onClick = onPickFolder,
                )
                PrefSwitch(
                    title = R.string.pref_recursive,
                    key = WallpaperPrefs.KEY_RECURSIVE,
                    default = WallpaperPrefs.DEFAULT_RECURSIVE,
                ) { checked ->
                    if (checked) R.string.pref_recursive_summary_on else R.string.pref_recursive_summary_off
                }
                StoragePreferences(
                    storageLevel = storageLevel,
                    onRequestAllFiles = onRequestAllFiles,
                    onRequestMediaOnly = onRequestMediaOnly,
                )
                ArrowPreference(
                    title = stringResource(R.string.pref_manual_scan),
                    summary = when {
                        scanning -> stringResource(R.string.pref_manual_scan_summary_running)
                        indexedAt > 0L -> stringResource(
                            R.string.pref_manual_scan_summary_done,
                            SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(indexedAt)),
                        )
                        else -> stringResource(R.string.pref_manual_scan_summary)
                    },
                    onClick = onManualScan,
                )
            }
        }

        item { SmallTitle(text = stringResource(R.string.group_about)) }
        item {
            SettingsCard {
                ArrowPreference(
                    title = stringResource(R.string.pref_version),
                    summary = BuildConfig.VERSION_NAME,
                )
            }
        }
    }
}

/**
 * 概览页顶部状态卡片：使用 Miuix 原生 Card（默认 16dp 圆角、12dp 统一左右边距），
 * 启用时以 primaryContainer 轻着主题色，正文与诊断信息只用 Miuix 的标题/脚注层级，
 * 不再自绘大圆角浅底与多层嵌套面板，和下方设置卡片保持同一种卡片语言。
 */
@Composable
private fun StatusBanner(
    active: Boolean,
    indexedText: String,
    intervalText: String,
    lockText: String,
    shardLine: String?,
    switchLine: String?,
    onApply: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    val accent = if (active) scheme.primary else scheme.onSurfaceVariantSummary
    val titleColor = if (active) scheme.primary else scheme.onSurface
    val bodyColor = scheme.onSurfaceVariantSummary
    val chipBg = if (active) scheme.surface.copy(alpha = 0.65f) else scheme.surfaceContainerHigh
    val chipText = if (active) scheme.primary else scheme.onSurfaceVariantSummary

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .padding(top = 2.dp, bottom = 6.dp),
        insideMargin = PaddingValues(0.dp),
        colors = CardDefaults.defaultColors(
            color = if (active) scheme.primaryContainer.copy(alpha = 0.75f) else scheme.surfaceContainer,
        ),
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(
                            if (active) R.string.card_status_active else R.string.card_status_inactive,
                        ),
                        style = MiuixTheme.textStyles.title3,
                        fontWeight = FontWeight.SemiBold,
                        color = titleColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = stringResource(
                            if (active) R.string.card_status_active_desc else R.string.card_status_inactive_desc,
                        ),
                        modifier = Modifier.padding(top = 2.dp),
                        style = MiuixTheme.textStyles.footnote1,
                        color = bodyColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(10.dp))
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(accent.copy(alpha = 0.12f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = MiuixIcons.Symbol.Ok.toImageVector(),
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = accent,
                    )
                }
            }

            Row(
                modifier = Modifier.padding(top = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                StatChip(text = indexedText, background = chipBg, color = chipText, modifier = Modifier.weight(1.3f))
                StatChip(text = intervalText, background = chipBg, color = chipText, modifier = Modifier.weight(1f))
                StatChip(text = lockText, background = chipBg, color = chipText, modifier = Modifier.weight(1f))
            }

            // 运行态诊断（分区进度 / 上次切图）：直接以脚注呈现，不再叠嵌套面板
            if (shardLine != null || switchLine != null) {
                Column(
                    modifier = Modifier.padding(top = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    if (shardLine != null) {
                        Text(
                            text = shardLine,
                            style = MiuixTheme.textStyles.footnote1,
                            color = bodyColor.copy(alpha = 0.9f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (switchLine != null) {
                        Text(
                            text = switchLine,
                            style = MiuixTheme.textStyles.footnote1,
                            color = bodyColor.copy(alpha = 0.75f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            TextButton(
                text = stringResource(
                    if (active) R.string.action_reapply_wallpaper else R.string.action_set_wallpaper,
                ),
                onClick = onApply,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp),
                colors = ButtonDefaults.textButtonColorsPrimary(),
            )
        }
    }
}

/** 单行统计胶囊：不换行、超长省略，避免拥挤折行。 */
@Composable
private fun RowScope.StatChip(
    text: String,
    background: Color,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        modifier = modifier
            .clip(RoundedCornerShape(9.dp))
            .background(background)
            .padding(horizontal = 6.dp, vertical = 5.dp),
        style = MiuixTheme.textStyles.footnote1,
        color = color,
        textAlign = TextAlign.Center,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
    )
}

// ============================ 显示与缩放 ============================

@Composable
private fun DisplayTab(
    contentPadding: PaddingValues,
    scrollConnection: NestedScrollConnection,
    appearance: AppearanceState,
) {
    SettingsPage(contentPadding, scrollConnection) {
        item { SmallTitle(text = stringResource(R.string.group_display)) }
        item {
            SettingsCard {
                PrefDropdown(
                    R.string.pref_scale_mode,
                    R.array.scale_entries,
                    WallpaperPrefs.KEY_SCALE_MODE,
                    WallpaperPrefs.DEFAULT_SCALE_MODE,
                    summaries = SCALE_SUMMARIES,
                )
                PrefDropdown(
                    R.string.pref_background,
                    R.array.background_entries,
                    WallpaperPrefs.KEY_BACKGROUND,
                    WallpaperPrefs.DEFAULT_BACKGROUND,
                )
                ReflectionPreferences()
            }
        }

        item { SmallTitle(text = stringResource(R.string.group_compat)) }
        item {
            SettingsCard {
                PrefSwitch(
                    R.string.pref_auto_rotate,
                    WallpaperPrefs.KEY_EXIF,
                    WallpaperPrefs.DEFAULT_EXIF,
                ) { R.string.pref_auto_rotate_summary }
                PrefSwitch(
                    R.string.pref_square_fix,
                    WallpaperPrefs.KEY_SQUARE_FIX,
                    WallpaperPrefs.defaultSquareFix,
                ) { R.string.pref_square_fix_summary }
            }
        }

        item { SmallTitle(text = stringResource(R.string.group_scroll)) }
        item { ScrollPreferences() }

        item { SmallTitle(text = stringResource(R.string.group_interface)) }
        item {
            SettingsCard {
                AppearancePreferences(appearance)
            }
        }
    }
}

/** 界面外观：页面缩放 / 卡片材质 / 玻璃栏 / 应用背景图。 */
@Composable
private fun AppearancePreferences(appearance: AppearanceState) {
    val context = LocalContext.current
    val pageScaleItems = stringArrayResource(R.array.ui_page_scale_entries).toList()
    val cardStyleItems = stringArrayResource(R.array.ui_card_style_entries).toList()
    val scrimItems = stringArrayResource(R.array.ui_bg_scrim_entries).toList()
    val pickBackground = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            appearance.changeBackgroundUri(uri.toString())
        }
    }
    GlassDropdownPreference(
        backdrop = LocalPageBackdrop.current,
        title = stringResource(R.string.pref_ui_page_scale),
        summary = stringResource(
            UI_PAGE_SCALE_SUMMARIES[
                appearance.pageScaleIndex.coerceIn(0, UI_PAGE_SCALE_SUMMARIES.lastIndex)
            ],
        ),
        items = pageScaleItems,
        selectedIndex = appearance.pageScaleIndex,
        onSelectedIndexChange = { appearance.changePageScale(it) },
    )
    GlassDropdownPreference(
        backdrop = LocalPageBackdrop.current,
        title = stringResource(R.string.pref_ui_card_style),
        summary = stringResource(
            UI_CARD_STYLE_SUMMARIES[
                appearance.cardStyleIndex.coerceIn(0, UI_CARD_STYLE_SUMMARIES.lastIndex)
            ],
        ),
        items = cardStyleItems,
        selectedIndex = appearance.cardStyleIndex,
        onSelectedIndexChange = { appearance.changeCardStyle(it) },
    )
    SwitchPreference(
        checked = appearance.glassBars,
        onCheckedChange = { appearance.changeGlassBars(it) },
        title = stringResource(R.string.pref_ui_glass_bars),
        summary = stringResource(
            if (appearance.glassBars) R.string.pref_ui_glass_bars_summary_on
            else R.string.pref_ui_glass_bars_summary_off,
        ),
    )
    if (appearance.backgroundUri == null) {
        ArrowPreference(
            title = stringResource(R.string.pref_ui_bg_image),
            summary = stringResource(R.string.pref_ui_bg_image_summary),
            onClick = { pickBackground.launch(arrayOf("image/*")) },
        )
    } else {
        ArrowPreference(
            title = stringResource(R.string.pref_ui_bg_image_change),
            summary = stringResource(R.string.pref_ui_bg_image_change_summary),
            onClick = { pickBackground.launch(arrayOf("image/*")) },
        )
        GlassDropdownPreference(
            backdrop = LocalPageBackdrop.current,
            title = stringResource(R.string.pref_ui_bg_scrim),
            summary = stringResource(
                UI_BG_SCRIM_SUMMARIES[
                    appearance.bgScrimIndex.coerceIn(0, UI_BG_SCRIM_SUMMARIES.lastIndex)
                ],
            ),
            items = scrimItems,
            selectedIndex = appearance.bgScrimIndex,
            onSelectedIndexChange = { appearance.changeBgScrim(it) },
        )
        ArrowPreference(
            title = stringResource(R.string.pref_ui_bg_image_clear),
            summary = stringResource(R.string.pref_ui_bg_image_clear_summary),
            onClick = { appearance.changeBackgroundUri(null) },
        )
    }
}

private val UI_PAGE_SCALE_SUMMARIES = listOf(
    R.string.pref_ui_page_scale_summary_small,
    R.string.pref_ui_page_scale_summary_standard,
    R.string.pref_ui_page_scale_summary_large,
)

private val UI_CARD_STYLE_SUMMARIES = listOf(
    R.string.pref_ui_card_style_summary_default,
    R.string.pref_ui_card_style_summary_soft,
    R.string.pref_ui_card_style_summary_clear,
)

private val UI_BG_SCRIM_SUMMARIES = listOf(
    R.string.pref_ui_bg_scrim_summary_none,
    R.string.pref_ui_bg_scrim_summary_light,
    R.string.pref_ui_bg_scrim_summary_medium,
    R.string.pref_ui_bg_scrim_summary_deep,
)

private val SCALE_SUMMARIES = listOf(
    R.string.pref_scale_mode_summary_crop,
    R.string.pref_scale_mode_summary_fit,
    R.string.pref_scale_mode_summary_medium,
)

// ============================ 切换与锁屏 ============================

@Composable
private fun SwitchTab(
    contentPadding: PaddingValues,
    scrollConnection: NestedScrollConnection,
    lockFolderRefresh: Int,
    onPickLockFolder: () -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember { WallpaperPrefs.prefs(context) }
    val transitionItems = stringArrayResource(R.array.transition_entries).toList()
    var transitionIndex by remember {
        mutableIntStateOf(
            prefs.getInt(WallpaperPrefs.KEY_TRANSITION, WallpaperPrefs.DEFAULT_TRANSITION)
                .coerceIn(0, transitionItems.lastIndex),
        )
    }
    SettingsPage(contentPadding, scrollConnection) {
        item { SmallTitle(text = stringResource(R.string.group_switch)) }
        item {
            SettingsCard {
                PrefDropdown(
                    R.string.pref_interval,
                    R.array.interval_entries,
                    WallpaperPrefs.KEY_INTERVAL,
                    WallpaperPrefs.DEFAULT_INTERVAL,
                )
                PrefDropdown(
                    R.string.pref_order,
                    R.array.order_entries,
                    WallpaperPrefs.KEY_ORDER,
                    WallpaperPrefs.DEFAULT_ORDER,
                )
                PrefDropdown(
                    R.string.pref_shard_period,
                    R.array.shard_period_entries,
                    WallpaperPrefs.KEY_SHARD_PERIOD,
                    WallpaperPrefs.DEFAULT_SHARD_PERIOD,
                    summaries = SHARD_PERIOD_SUMMARIES,
                )
            }
        }

        item { SmallTitle(text = stringResource(R.string.group_gesture)) }
        item {
            SettingsCard {
                PrefSwitch(
                    title = R.string.pref_double_tap,
                    key = WallpaperPrefs.KEY_DOUBLE_TAP,
                    default = WallpaperPrefs.DEFAULT_DOUBLE_TAP,
                ) { checked ->
                    if (checked) R.string.pref_double_tap_summary_on else R.string.pref_double_tap_summary_off
                }
                PrefSwitch(
                    title = R.string.pref_return_switch,
                    key = WallpaperPrefs.KEY_RETURN_SWITCH,
                    default = WallpaperPrefs.DEFAULT_RETURN_SWITCH,
                ) { checked ->
                    if (checked) {
                        R.string.pref_return_switch_summary_on
                    } else {
                        R.string.pref_return_switch_summary_off
                    }
                }
            }
        }

        item { SmallTitle(text = stringResource(R.string.group_transition)) }
        item {
            SettingsCard {
                GlassDropdownPreference(
                    backdrop = LocalPageBackdrop.current,
                    items = transitionItems,
                    selectedIndex = transitionIndex,
                    title = stringResource(R.string.pref_transition),
                    onSelectedIndexChange = { idx ->
                        transitionIndex = idx
                        prefs.edit { putInt(WallpaperPrefs.KEY_TRANSITION, idx) }
                    },
                )
                if (transitionIndex != TransitionMode.NONE.ordinal) {
                    PrefDropdown(
                        R.string.pref_transition_duration,
                        R.array.duration_entries,
                        WallpaperPrefs.KEY_TRANSITION_DURATION,
                        WallpaperPrefs.DEFAULT_TRANSITION_DURATION,
                    )
                }
                PrefDropdown(
                    R.string.pref_screen_transition,
                    R.array.screen_transition_entries,
                    WallpaperPrefs.KEY_SCREEN_TRANSITION,
                    WallpaperPrefs.DEFAULT_SCREEN_TRANSITION,
                    summaries = SCREEN_TRANSITION_SUMMARIES,
                )
            }
        }

        item { SmallTitle(text = stringResource(R.string.group_power)) }
        item {
            LockScreenPreferences(
                lockFolderRefresh = lockFolderRefresh,
                onPickLockFolder = onPickLockFolder,
            )
        }
    }
}

/** 与 ScreenTransition 枚举 / R.array.screen_transition_entries 一一对应。 */
private val SHARD_PERIOD_SUMMARIES = listOf(
    R.string.pref_shard_period_summary_off,
    R.string.pref_shard_period_summary_30,
    R.string.pref_shard_period_summary_60,
    R.string.pref_shard_period_summary_180,
    R.string.pref_shard_period_summary_360,
)

private val SCREEN_TRANSITION_SUMMARIES = listOf(
    R.string.pref_screen_transition_summary_follow,
    R.string.pref_screen_transition_summary_crossfade,
    R.string.pref_screen_transition_summary_fade_inout,
    R.string.pref_screen_transition_summary_zoom_inout,
    R.string.pref_screen_transition_summary_zoom_slide,
    R.string.pref_screen_transition_summary_wipe,
    R.string.pref_screen_transition_summary_card,
    R.string.pref_screen_transition_summary_random,
)

// ============================ 通用组件 ============================

/** 图片文件夹：摘要显示真实路径与图片数量，流式边扫边更新计数。lock=true 时显示锁屏图源。 */
@Composable
private fun FolderPreference(refreshKey: Int, lock: Boolean, onClick: () -> Unit) {
    val context = LocalContext.current
    val emptySummary = stringResource(R.string.pref_folder_summary_empty)
    val uriKey = if (lock) WallpaperPrefs.KEY_LOCK_FOLDER_URI else WallpaperPrefs.KEY_FOLDER_URI
    val pathKey = if (lock) WallpaperPrefs.KEY_LOCK_FOLDER_PATH else WallpaperPrefs.KEY_FOLDER_PATH
    val prefs = remember { WallpaperPrefs.prefs(context) }

    // 不再为了显示一行摘要去扫全库：路径直接读偏好，张数读上次统计的缓存
    val summary = remember(refreshKey, lock) {
        val folderPath = prefs.getString(pathKey, null)
            ?: prefs.getString(uriKey, null) // 兼容早期用系统选择器保存的条目
        when {
            folderPath == null -> emptySummary
            lock -> folderPath
            else -> {
                val cached = prefs.getInt(WallpaperPrefs.KEY_INDEXED_COUNT, -1)
                if (cached > 0) {
                    context.getString(R.string.pref_folder_summary_count, folderPath, cached)
                } else {
                    folderPath
                }
            }
        }
    }

    ArrowPreference(
        title = stringResource(if (lock) R.string.pref_lock_folder else R.string.pref_folder),
        summary = summary,
        onClick = onClick,
    )
}

@Composable
private fun StoragePreferences(
    storageLevel: StorageAccess.Level,
    onRequestAllFiles: () -> Unit,
    onRequestMediaOnly: () -> Unit,
) {
    ArrowPreference(
        title = stringResource(R.string.pref_storage),
        summary = stringResource(
            when (storageLevel) {
                StorageAccess.Level.ALL_FILES -> R.string.pref_storage_granted_all
                StorageAccess.Level.MEDIA_IMAGES -> R.string.pref_storage_granted_media
                StorageAccess.Level.NONE -> R.string.pref_storage_denied
            },
        ),
        onClick = onRequestAllFiles,
    )
    if (StorageAccess.usesAllFilesSettings && storageLevel == StorageAccess.Level.NONE) {
        ArrowPreference(
            title = stringResource(R.string.pref_media_only),
            summary = stringResource(R.string.pref_media_only_summary),
            onClick = onRequestMediaOnly,
        )
    }
}

@Composable
private fun ReflectionPreferences() {
    val context = LocalContext.current
    val prefs = remember { WallpaperPrefs.prefs(context) }
    var showReflection by remember {
        mutableStateOf(prefs.getBoolean(WallpaperPrefs.KEY_REFLECTION, WallpaperPrefs.DEFAULT_REFLECTION))
    }
    SwitchPreference(
        checked = showReflection,
        onCheckedChange = {
            showReflection = it
            prefs.edit { putBoolean(WallpaperPrefs.KEY_REFLECTION, it) }
        },
        title = stringResource(R.string.pref_reflection),
        summary = stringResource(
            if (showReflection) R.string.pref_reflection_summary_on
            else R.string.pref_reflection_summary_off,
        ),
    )
    if (showReflection) {
        PrefDropdown(
            R.string.pref_reflection_height,
            R.array.reflection_height_entries,
            WallpaperPrefs.KEY_REFLECTION_HEIGHT,
            WallpaperPrefs.DEFAULT_REFLECTION_HEIGHT,
        )
        PrefDropdown(
            R.string.pref_reflection_alpha,
            R.array.reflection_alpha_entries,
            WallpaperPrefs.KEY_REFLECTION_ALPHA,
            WallpaperPrefs.DEFAULT_REFLECTION_ALPHA,
        )
    }
}

@Composable
private fun ScrollPreferences() {
    val context = LocalContext.current
    val prefs = remember { WallpaperPrefs.prefs(context) }
    var follow by remember {
        mutableStateOf(prefs.getBoolean(WallpaperPrefs.KEY_FOLLOW_SCROLL, WallpaperPrefs.DEFAULT_FOLLOW_SCROLL))
    }
    var perScreen by remember {
        mutableStateOf(prefs.getBoolean(WallpaperPrefs.KEY_PER_SCREEN, WallpaperPrefs.DEFAULT_PER_SCREEN))
    }
    SettingsCard {
        SwitchPreference(
            checked = follow,
            onCheckedChange = {
                follow = it
                prefs.edit { putBoolean(WallpaperPrefs.KEY_FOLLOW_SCROLL, it) }
            },
            title = stringResource(R.string.pref_follow_scroll),
            summary = stringResource(
                when {
                    !follow -> R.string.pref_follow_scroll_off_summary
                    perScreen -> R.string.pref_follow_scroll_summary_per_screen
                    else -> R.string.pref_follow_scroll_summary
                },
            ),
        )
        SwitchPreference(
            checked = perScreen,
            onCheckedChange = {
                perScreen = it
                prefs.edit { putBoolean(WallpaperPrefs.KEY_PER_SCREEN, it) }
            },
            title = stringResource(R.string.pref_per_screen),
            summary = stringResource(R.string.pref_per_screen_summary),
        )
    }
}

@Composable
private fun LockScreenPreferences(
    lockFolderRefresh: Int,
    onPickLockFolder: () -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember { WallpaperPrefs.prefs(context) }
    var lockEnabled by remember {
        mutableStateOf(prefs.getBoolean(WallpaperPrefs.KEY_LOCK_ENABLED, WallpaperPrefs.DEFAULT_LOCK_ENABLED))
    }
    SettingsCard {
        SwitchPreference(
            checked = lockEnabled,
            onCheckedChange = {
                lockEnabled = it
                prefs.edit { putBoolean(WallpaperPrefs.KEY_LOCK_ENABLED, it) }
            },
            title = stringResource(R.string.pref_lockscreen_independent),
            summary = stringResource(
                if (lockEnabled) R.string.pref_lockscreen_independent_summary_on
                else R.string.pref_lockscreen_independent_summary_off,
            ),
        )
        if (lockEnabled) {
            FolderPreference(
                refreshKey = lockFolderRefresh,
                lock = true,
                onClick = onPickLockFolder,
            )
            // 锁屏独立缩放：仅在启用锁屏独立图源时出现，紧跟在“锁屏图片文件夹”下方
            LockScalePreference()
        }
        PrefSwitch(
            title = R.string.pref_pause_on_battery_saver,
            key = WallpaperPrefs.KEY_POWER_SAVE,
            default = WallpaperPrefs.DEFAULT_POWER_SAVE,
        ) { R.string.pref_pause_on_battery_saver_summary }
    }
}

/**
 * 锁屏缩放方式：0=跟随桌面（存 null），1..3 对应 [com.multipicture.next.data.ScaleMode] 的
 * CENTER_CROP / FIT_CENTER / MEDIUM_CROP，壁纸服务按 Keyguard 状态取值。
 */
@Composable
private fun LockScalePreference() {
    val context = LocalContext.current
    val prefs = remember { WallpaperPrefs.prefs(context) }
    val items = stringArrayResource(R.array.lock_scale_entries).toList()
    var selected by remember {
        mutableIntStateOf(
            prefs.getInt(WallpaperPrefs.KEY_LOCK_SCALE_MODE, WallpaperPrefs.DEFAULT_LOCK_SCALE_MODE)
                .coerceIn(0, items.lastIndex),
        )
    }
    val summary = if (selected == 0) {
        stringResource(R.string.pref_lock_scale_mode_summary_follow)
    } else {
        stringResource(SCALE_SUMMARIES[(selected - 1).coerceIn(0, SCALE_SUMMARIES.lastIndex)])
    }
    GlassDropdownPreference(
        backdrop = LocalPageBackdrop.current,
        items = items,
        selectedIndex = selected,
        title = stringResource(R.string.pref_lock_scale_mode),
        summary = summary,
        onSelectedIndexChange = { idx ->
            selected = idx
            prefs.edit { putInt(WallpaperPrefs.KEY_LOCK_SCALE_MODE, idx) }
        },
    )
}

/** HyperOS 风格卡片容器：左右 12dp 留边、卡片间 6dp 呼吸间距；内部不留额外内边距。 */
@Composable
private fun SettingsCard(content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .padding(bottom = 6.dp),
        insideMargin = PaddingValues(0.dp),
        colors = CardDefaults.defaultColors(
            color = MiuixTheme.colorScheme.surfaceContainer.copy(alpha = LocalCardAlpha.current),
        ),
        content = content,
    )
}

@Composable
private fun PrefDropdown(
    @StringRes title: Int,
    @ArrayRes entries: Int,
    key: String,
    default: Int,
    summaries: List<Int>? = null,
) {
    val context = LocalContext.current
    val prefs = remember { WallpaperPrefs.prefs(context) }
    val items = stringArrayResource(entries).toList()
    var selected by remember {
        mutableIntStateOf(prefs.getInt(key, default).coerceIn(0, items.lastIndex))
    }
    GlassDropdownPreference(
        backdrop = LocalPageBackdrop.current,
        items = items,
        selectedIndex = selected,
        title = stringResource(title),
        summary = summaries?.getOrNull(selected)?.let { stringResource(it) },
        onSelectedIndexChange = { idx ->
            selected = idx
            prefs.edit { putInt(key, idx) }
        },
    )
}

@Composable
private fun PrefSwitch(
    @StringRes title: Int,
    key: String,
    default: Boolean,
    summary: (Boolean) -> Int,
) {
    val context = LocalContext.current
    val prefs = remember { WallpaperPrefs.prefs(context) }
    var checked by remember { mutableStateOf(prefs.getBoolean(key, default)) }
    SwitchPreference(
        checked = checked,
        onCheckedChange = {
            checked = it
            prefs.edit { putBoolean(key, it) }
        },
        title = stringResource(title),
        summary = stringResource(summary(checked)),
    )
}

/** 分区索引运行态快照（服务写入 SharedPreferences，这里只读）。 */
private data class ShardStatus(
    val index: Int,
    val count: Int,
    val size: Int,
    val position: Int,
    val nextAtMs: Long,
)

/** 每秒读一次分区运行态：分区切换、进度推进、轮换倒计时都能实时反映。 */
@Composable
private fun rememberShardStatus(refreshKey: Int): State<ShardStatus?> {
    val context = LocalContext.current
    return produceState<ShardStatus?>(initialValue = null, refreshKey) {
        val prefs = WallpaperPrefs.prefs(context)
        while (true) {
            val nextAt = prefs.getLong(WallpaperPrefs.KEY_SHARD_NEXT_AT, 0L)
            value = if (nextAt <= 0L) {
                null
            } else {
                ShardStatus(
                    index = prefs.getInt(WallpaperPrefs.KEY_SHARD_INDEX, 0),
                    count = prefs.getInt(WallpaperPrefs.KEY_SHARD_COUNT, 1).coerceAtLeast(1),
                    size = prefs.getInt(WallpaperPrefs.KEY_SHARD_SIZE, 0),
                    position = prefs.getInt(WallpaperPrefs.KEY_SHARD_POS, 0),
                    nextAtMs = nextAt,
                )
            }
            delay(1000L)
        }
    }
}

/** 把「还有多久轮换」格式化成人话。 */
/**
 * 上次切图的墙上时间（毫秒），每秒刷新一次。
 *
 * 状态卡用它显示「上次切图 x 前」：如果这个数字一直涨、早已超过切换间隔，
 * 说明定时器确实没跑（被系统冻结 / 心跳没续上），而不是「切了但没看出来」。
 */
@Composable
private fun rememberLastSwitchWall(refreshKey: Int): State<Long> {
    val context = LocalContext.current
    val prefs = remember { WallpaperPrefs.prefs(context) }
    return produceState(initialValue = prefs.getLong(WallpaperPrefs.KEY_LAST_SWITCH_WALL, 0L), refreshKey) {
        while (true) {
            value = prefs.getLong(WallpaperPrefs.KEY_LAST_SWITCH_WALL, 0L)
            delay(1000L)
        }
    }
}

/**
 * 自动切图次数：服务端每自动切一次就 +1。这个数字不涨，说明节拍器没跑；
 * 它在涨但画面没变，说明切到了同一张（预取/索引的问题）。
 */
@Composable
private fun rememberAutoFires(refreshKey: Int): State<Int> {
    val context = LocalContext.current
    val prefs = remember { WallpaperPrefs.prefs(context) }
    return produceState(initialValue = prefs.getInt(WallpaperPrefs.KEY_AUTO_FIRES, 0), refreshKey) {
        while (true) {
            value = prefs.getInt(WallpaperPrefs.KEY_AUTO_FIRES, 0)
            delay(1000L)
        }
    }
}

/** 把毫秒差格式化成「x 秒 / x 分 / x 小时」的短文案。 */
private fun formatElapsed(ms: Long): String {
    val totalSeconds = (ms / 1000L).coerceAtLeast(0L)
    return when {
        totalSeconds >= 3600L -> "${totalSeconds / 3600L} 小时 ${(totalSeconds % 3600L) / 60L} 分"
        totalSeconds >= 60L -> "${totalSeconds / 60L} 分"
        else -> "${totalSeconds} 秒"
    }
}

private fun formatShardRemaining(ms: Long): String {
    val totalSeconds = (ms.coerceAtLeast(0L)) / 1000L
    return when {
        totalSeconds >= 3600L -> "${totalSeconds / 3600L} 小时 ${(totalSeconds % 3600L) / 60L} 分"
        totalSeconds >= 60L -> "${totalSeconds / 60L} 分"
        else -> "${totalSeconds} 秒"
    }
}

/** 解码设置页背景图：限制到 1080 宽以内，避免直接解码大图 OOM；失败返回 null。 */
private fun loadAppBackground(context: Context, uriString: String?): ImageBitmap? {
    if (uriString.isNullOrBlank()) return null
    return runCatching {
        val source = ImageDecoder.createSource(context.contentResolver, Uri.parse(uriString))
        val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val targetWidth = 1080
            if (info.size.width > targetWidth) {
                val scale = targetWidth.toFloat() / info.size.width
                decoder.setTargetSize(
                    targetWidth,
                    (info.size.height * scale).toInt().coerceAtLeast(1),
                )
            }
        }
        bitmap.asImageBitmap()
    }.getOrNull()
}

private fun Context.toast(@StringRes message: Int) {
    Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
}

// ============================ 底部导航 ============================

private fun tabIcon(tab: SettingsTab): ImageVector = when (tab) {
    SettingsTab.OVERVIEW -> MiuixIcons.Symbol.HomeScreen.toImageVector()
    SettingsTab.DISPLAY -> MiuixIcons.Symbol.Image.toImageVector()
    SettingsTab.SWITCH -> MiuixIcons.Symbol.Replace.toImageVector()
}
