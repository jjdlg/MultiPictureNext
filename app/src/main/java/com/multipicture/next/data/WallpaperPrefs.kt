package com.multipicture.next.data

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import androidx.core.content.edit
import androidx.core.net.toUri

/** 缩放 / 裁切模式。序号与 `R.array.scale_entries` 一一对应。 */
enum class ScaleMode {
    /** 铺满全屏：等比放大到覆盖整个视口，多出部分裁掉。 */
    CENTER_CROP,
    /** 显示完整图片：等比缩放到完全放进视口，空余部分留白。 */
    FIT_CENTER,
    /** 中等裁切：缩放倍数取前两者的几何平均，裁掉一部分、也留一部分白边。 */
    MEDIUM_CROP,
}

/** 图片顺序。序号与 `R.array.order_entries` 一一对应。 */
enum class SortOrder { RANDOM, NAME, MODIFIED }

/** 留白区域背景。序号与 `R.array.background_entries` 一一对应。 */
enum class BackgroundMode { BLACK, WHITE, BLUR }

/** 切图过渡效果。序号与 `R.array.transition_entries` 一一对应。 */
enum class TransitionMode { FADE, SLIDE, ZOOM, FLIP, RANDOM, NONE }

/**
 * 屏与屏之间的过渡动画：桌面滑动翻页时，相邻两屏图片各自的位移/缩放/透明度。
 *
 * 对齐原版 MultiPictureLiveWallpaper 的 `draw.transition`（`getTransitionEffect()`），
 * 取其中的 2D 子集：none/slide → [FOLLOW]，crossfade → [CROSSFADE]，
 * fade_inout → [FADE_INOUT]，zoom_inout → [ZOOM_INOUT]，zoom_slide → [ZOOM_SLIDE]，
 * wipe → [WIPE]，card → [CARD]，random → [RANDOM]。
 *
 * 原版的 cube / cube_inside / rotation_3d / swing / swap / bookshelf / slide_3d 依赖 GL 的
 * 透视与逐面渲染，Canvas 下无法等价实现，故未纳入；需要时可按 [RANDOM] 之外的枚举继续扩展。
 *
 * 序号与 `R.array.screen_transition_entries` 一一对应。
 */
enum class ScreenTransition {
    /** 跟手滑动：图片随桌面 1:1 平移，不做额外特效（即原版的 slide，也是本项目改造前的行为）。 */
    FOLLOW,
    /** 交叉淡入：两屏都停在原位，旧的淡出、新的淡入。 */
    CROSSFADE,
    /** 淡出淡入：中途经过背景色，再淡入下一屏。 */
    FADE_INOUT,
    /** 缩放进出：图片以半速平移，并向中心收缩。 */
    ZOOM_INOUT,
    /** 缩放滑动：图片跟手平移 + 向中心缩放 + 尾部淡出。 */
    ZOOM_SLIDE,
    /** 擦除：两屏都停在原位，各自露出一条随时间收放的竖条，中间合拢。 */
    WIPE,
    /** 卡片：新的一屏从侧上方盖上来，旧的一屏保持不动。 */
    CARD,
    /** 随机：每开始一次翻页，在 [FOLLOW]..[CARD] 中轮转取一个（对齐原版 random 的取法）。 */
    RANDOM,
}

/** 壁纸服务读取的一份完整配置快照。 */
data class WallpaperConfig(
    val folderUri: Uri?,
    val folderPath: String?,
    val order: SortOrder,
    val scaleMode: ScaleMode,
    val background: BackgroundMode,
    val respectExif: Boolean,
    val followScroll: Boolean,
    val perScreen: Boolean,
    val squareSurfaceFix: Boolean,
    /** 递归读取子文件夹。 */
    val recursive: Boolean,
    /** 自动切换间隔的下标（对应 R.array.interval_entries）。 */
    val intervalIndex: Int,
    /** 桌面双击切换下一张。 */
    val doubleTap: Boolean,
    /** 锁屏使用独立图源。 */
    val lockEnabled: Boolean,
    val lockFolderUri: Uri?,
    val lockFolderPath: String?,
    /** 锁屏专用缩放方式；null 表示“跟随桌面”。 */
    val lockScreenScaleMode: ScaleMode?,
    /** 回到桌面就换一张（关闭时只在到点后补切一次）。 */
    val returnSwitch: Boolean,
    /** 分区索引的分区时长下标（对应 R.array.shard_period_entries）。 */
    val shardPeriodIndex: Int,
    /** 切图过渡效果模式。 */
    val transitionMode: TransitionMode,
    /** 过渡动画时长（毫秒）。 */
    val transitionDurationMs: Long,
    /** 屏间过渡动画下标（对应 R.array.screen_transition_entries）。 */
    val screenTransitionIndex: Int,
    /** 是否显示底部倒影。 */
    val showReflection: Boolean,
    /** 倒影高度与图片高度之比。 */
    val reflectionHeightRatio: Float,
    /** 倒影最高点的不透明度（0..1）。 */
    val reflectionMaxAlpha: Float,
    /** 省电模式开启时暂停自动切换。 */
    val powerSave: Boolean,
) {
    /** 自动切换间隔（毫秒）；0 表示从不自动切换。 */
    val intervalMs: Long get() = WallpaperPrefs.intervalMsOf(intervalIndex)

    /**
     * 分区索引下的分区时长（毫秒）；0 表示关闭分区索引、退回「整库常驻内存」的老模式。
     *
     * 开启后每次只把一个分区（约 1/24 图库）读进内存，按这个时长轮换到下一个分区，
     * 42 万张量级下常驻内存可从上百 MB 降到几 MB。
     */
    val shardPeriodMs: Long get() = WallpaperPrefs.shardPeriodMsOf(shardPeriodIndex)

    /** 锁屏实际生效的缩放方式：配置了独立项就用它，否则继承桌面。 */
    val effectiveLockScaleMode: ScaleMode get() = lockScreenScaleMode ?: scaleMode

    /** 按当前是否锁屏取出该用的缩放方式，绘制/解码统一走这里。 */
    fun scaleModeFor(locked: Boolean): ScaleMode = if (locked) effectiveLockScaleMode else scaleMode

    /** 屏与屏切换时实际使用的过渡效果。 */
    val screenTransition: ScreenTransition
        get() = ScreenTransition.entries.getOrElse(screenTransitionIndex) { ScreenTransition.RANDOM }
}

/**
 * 设置项的持久化（SharedPreferences）。设置页与壁纸服务运行在同一进程，
 * 服务通过 [SharedPreferences.OnSharedPreferenceChangeListener] 实时感知变更。
 */
object WallpaperPrefs {
    private const val FILE = "wallpaper_settings"

    const val KEY_FOLDER_URI = "folder_tree_uri"
    const val KEY_FOLDER_PATH = "folder_path"
    const val KEY_ORDER = "order"
    const val KEY_SCALE_MODE = "scale_mode"
    const val KEY_BACKGROUND = "background"
    const val KEY_EXIF = "exif_rotate"
    const val KEY_FOLLOW_SCROLL = "follow_scroll"
    const val KEY_PER_SCREEN = "per_screen"
    const val KEY_SQUARE_FIX = "square_surface_fix"
    const val KEY_RECURSIVE = "recursive_scan"
    const val KEY_INTERVAL = "interval_index"
    const val KEY_DOUBLE_TAP = "double_tap"
    const val KEY_LOCK_ENABLED = "lockscreen_independent"
    const val KEY_LOCK_FOLDER_URI = "lock_folder_tree_uri"
    const val KEY_LOCK_FOLDER_PATH = "lock_folder_path"
    const val KEY_LOCK_SCALE_MODE = "lock_scale_mode"
    const val KEY_RETURN_SWITCH = "return_switch"

    /** 上次真正显示出来的图片（key / index）：进程被系统回收后据此续上，避免回到第一张。 */
    const val KEY_LAST_SHOWN_KEY = "last_shown_key"
    const val KEY_LAST_SHOWN_INDEX = "last_shown_index"
    const val KEY_TRANSITION = "transition_mode"
    /** 分区索引的分区时长下标；0 = 关闭分区索引。 */
    const val KEY_SHARD_PERIOD = "shard_period"

    // ---- 分区索引运行态（仅供设置页展示，服务写入） ----
    /** 当前分区号（0 起）。 */
    const val KEY_SHARD_INDEX = "shard_index_current"
    /** 当前分区里的图片张数。 */
    const val KEY_SHARD_SIZE = "shard_size"
    /** 本分区已播放到的位置（0 起，0 表示还没切过）。 */
    const val KEY_SHARD_POS = "shard_position"
    /** 有图的分区总数（用于「分区 7/24」里的分母）。 */
    const val KEY_SHARD_COUNT = "shard_count"
    /** 下次轮换的墙上时间（System.currentTimeMillis），0 表示分区模式未启用。 */
    const val KEY_SHARD_NEXT_AT = "shard_next_at"

    // ---- 图片数量缓存（避免每次进设置页都全库扫一遍） ----
    /** 上次统计到的图片张数；-1 表示还没统计过。 */
    const val KEY_INDEXED_COUNT = "indexed_count"
    /** 上次统计的时间（System.currentTimeMillis）。 */
    const val KEY_INDEXED_AT = "indexed_at"

    /**
     * 上次成功切图的墙上时间（System.currentTimeMillis）。
     *
     * 用它而不是 elapsedRealtime 记录，是为了让「进程被杀 / 被系统重建」后
     * 也能算出「已经过了多久」，重建引擎时不会从头重新计时。
     */
    const val KEY_LAST_SWITCH_WALL = "last_switch_wall"

    /** 本次运行周期内自动切图的次数（状态卡展示，用于判断定时器有没有跑）。 */
    const val KEY_AUTO_FIRES = "auto_fires"

    const val KEY_TRANSITION_DURATION = "transition_duration"
    const val KEY_SCREEN_TRANSITION = "screen_transition"
    const val KEY_REFLECTION = "show_reflection"
    const val KEY_REFLECTION_HEIGHT = "reflection_height"
    const val KEY_REFLECTION_ALPHA = "reflection_alpha"
    const val KEY_POWER_SAVE = "pause_power_saver"

    // ---- 设置页界面外观（仅 UI 使用，壁纸服务不读取） ----
    const val KEY_UI_PAGE_SCALE = "ui_page_scale"
    const val KEY_UI_CARD_STYLE = "ui_card_style"
    const val KEY_UI_BG_IMAGE = "ui_bg_image"
    const val KEY_UI_GLASS_BARS = "ui_glass_bars"
    const val KEY_UI_BG_SCRIM = "ui_bg_scrim"

    const val DEFAULT_ORDER = 1              // 按文件名
    const val DEFAULT_SCALE_MODE = 0         // 铺满全屏
    const val DEFAULT_BACKGROUND = 0         // 黑色
    const val DEFAULT_EXIF = true
    const val DEFAULT_FOLLOW_SCROLL = true
    const val DEFAULT_PER_SCREEN = false
    const val DEFAULT_RECURSIVE = true
    const val DEFAULT_INTERVAL = 0           // 30 秒
    const val DEFAULT_DOUBLE_TAP = true
    const val DEFAULT_LOCK_ENABLED = false
    /** 锁屏缩放方式下标；0 = 跟随桌面，1..3 = ScaleMode.entries 顺序。 */
    const val DEFAULT_LOCK_SCALE_MODE = 0
    const val DEFAULT_RETURN_SWITCH = false
    /** 默认 1 小时轮换分区（用户 42 万张场景的推荐值）。 */
    const val DEFAULT_SHARD_PERIOD = 2

    const val DEFAULT_TRANSITION = 5         // NONE（无过渡）
    const val DEFAULT_TRANSITION_DURATION = 1 // 标准 0.6 秒
    /** 屏间过渡下标；0 = 跟手滑动，7 = 随机（对齐原版 draw.transition 默认 random）。 */
    const val DEFAULT_SCREEN_TRANSITION = 7
    const val DEFAULT_REFLECTION = false
    const val DEFAULT_REFLECTION_HEIGHT = 0  // 25%
    const val DEFAULT_REFLECTION_ALPHA = 0   // 淡
    const val DEFAULT_POWER_SAVE = true

    // ---- 设置页界面外观（仅 UI 使用） ----
    const val DEFAULT_UI_PAGE_SCALE = 1
    const val DEFAULT_UI_CARD_STYLE = 0
    const val DEFAULT_UI_GLASS_BARS = true
    const val DEFAULT_UI_BG_SCRIM = 0

    /** 与 R.array.interval_entries 一一对应的切换间隔（毫秒）；最后一项 0 = 从不。 */
    val INTERVAL_MS = longArrayOf(30_000L, 60_000L, 300_000L, 900_000L, 3_600_000L, 0L)

    /** 分区索引的分区时长：0=关闭、30 分钟、1 小时、3 小时、6 小时。 */
    val SHARD_PERIOD_MS = longArrayOf(0L, 30 * 60_000L, 60 * 60_000L, 180 * 60_000L, 360 * 60_000L)

    fun shardPeriodMsOf(index: Int): Long = SHARD_PERIOD_MS.getOrElse(index) { 0L }

    /** 与 R.array.duration_entries 一一对应的过渡动画时长（毫秒）。 */
    val TRANSITION_DURATION_MS = longArrayOf(300L, 600L, 1_200L)

    /** 与 R.array.reflection_height_entries 一一对应的倒影高度比例。 */
    val REFLECTION_HEIGHT_RATIOS = floatArrayOf(0.25f, 0.40f, 0.60f)

    /** 与 R.array.reflection_alpha_entries 一一对应的倒影最大不透明度（0..1）。 */
    val REFLECTION_MAX_ALPHAS = floatArrayOf(0.4f, 0.6f, 0.8f)

    /** 与 R.array.ui_page_scale_entries 一一对应的设置页缩放比例。 */
    val UI_PAGE_SCALES = floatArrayOf(0.92f, 1.0f, 1.08f)

    /** 与 R.array.ui_card_style_entries 一一对应的卡片透明度（1 = 实色）。 */
    val UI_CARD_ALPHAS = floatArrayOf(1f, 0.82f, 0.62f)

    /** 与 R.array.ui_bg_scrim_entries 一一对应的背景图主题色蒙层透明度。 */
    val UI_BG_SCRIMS = floatArrayOf(0f, 0.2f, 0.4f, 0.6f)

    fun intervalMsOf(index: Int): Long = INTERVAL_MS.getOrElse(index) { 0L }

    /**
     * 锁屏缩放方式下标 → [ScaleMode]。
     * 0 表示“跟随桌面”（返回 null），1..N 对应 `ScaleMode.entries`。
     */
    fun lockScaleModeOf(index: Int): ScaleMode? = ScaleMode.entries.getOrNull(index - 1)

    /** HyperOS / MIUI 的方形壁纸窗口修正：仅在小米系设备上默认开启。 */
    val defaultSquareFix: Boolean
        get() {
            val names = listOf(Build.MANUFACTURER, Build.BRAND).map { it.orEmpty().lowercase() }
            return names.any { it == "xiaomi" || it == "redmi" || it == "poco" }
        }

    fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun load(prefs: SharedPreferences): WallpaperConfig = WallpaperConfig(
        folderUri = prefs.getString(KEY_FOLDER_URI, null)?.toUri(),
        folderPath = prefs.getString(KEY_FOLDER_PATH, null),
        order = SortOrder.entries.getOrElse(prefs.getInt(KEY_ORDER, DEFAULT_ORDER)) { SortOrder.NAME },
        scaleMode = ScaleMode.entries.getOrElse(prefs.getInt(KEY_SCALE_MODE, DEFAULT_SCALE_MODE)) {
            ScaleMode.CENTER_CROP
        },
        background = BackgroundMode.entries.getOrElse(prefs.getInt(KEY_BACKGROUND, DEFAULT_BACKGROUND)) {
            BackgroundMode.BLACK
        },
        respectExif = prefs.getBoolean(KEY_EXIF, DEFAULT_EXIF),
        followScroll = prefs.getBoolean(KEY_FOLLOW_SCROLL, DEFAULT_FOLLOW_SCROLL),
        perScreen = prefs.getBoolean(KEY_PER_SCREEN, DEFAULT_PER_SCREEN),
        squareSurfaceFix = prefs.getBoolean(KEY_SQUARE_FIX, defaultSquareFix),
        recursive = prefs.getBoolean(KEY_RECURSIVE, DEFAULT_RECURSIVE),
        intervalIndex = prefs.getInt(KEY_INTERVAL, DEFAULT_INTERVAL)
            .coerceIn(0, INTERVAL_MS.lastIndex),
        doubleTap = prefs.getBoolean(KEY_DOUBLE_TAP, DEFAULT_DOUBLE_TAP),
        lockEnabled = prefs.getBoolean(KEY_LOCK_ENABLED, DEFAULT_LOCK_ENABLED),
        lockFolderUri = prefs.getString(KEY_LOCK_FOLDER_URI, null)?.toUri(),
        lockFolderPath = prefs.getString(KEY_LOCK_FOLDER_PATH, null),
        shardPeriodIndex = prefs.getInt(KEY_SHARD_PERIOD, DEFAULT_SHARD_PERIOD)
            .coerceIn(0, SHARD_PERIOD_MS.lastIndex),
        returnSwitch = prefs.getBoolean(KEY_RETURN_SWITCH, DEFAULT_RETURN_SWITCH),
        lockScreenScaleMode = lockScaleModeOf(
            prefs.getInt(KEY_LOCK_SCALE_MODE, DEFAULT_LOCK_SCALE_MODE),
        ),
        transitionMode = TransitionMode.entries.getOrElse(
            prefs.getInt(KEY_TRANSITION, DEFAULT_TRANSITION),
        ) { TransitionMode.NONE },
        transitionDurationMs = TRANSITION_DURATION_MS.getOrElse(
            prefs.getInt(KEY_TRANSITION_DURATION, DEFAULT_TRANSITION_DURATION),
        ) { 600L },
        screenTransitionIndex = prefs.getInt(KEY_SCREEN_TRANSITION, DEFAULT_SCREEN_TRANSITION)
            .coerceIn(0, ScreenTransition.entries.lastIndex),
        showReflection = prefs.getBoolean(KEY_REFLECTION, DEFAULT_REFLECTION),
        reflectionHeightRatio = REFLECTION_HEIGHT_RATIOS.getOrElse(
            prefs.getInt(KEY_REFLECTION_HEIGHT, DEFAULT_REFLECTION_HEIGHT),
        ) { 0.25f },
        reflectionMaxAlpha = REFLECTION_MAX_ALPHAS.getOrElse(
            prefs.getInt(KEY_REFLECTION_ALPHA, DEFAULT_REFLECTION_ALPHA),
        ) { 0.4f },
        powerSave = prefs.getBoolean(KEY_POWER_SAVE, DEFAULT_POWER_SAVE),
    )

    fun saveFolder(context: Context, uri: Uri, path: String?, lock: Boolean) {
        prefs(context).edit {
            if (lock) {
                putString(KEY_LOCK_FOLDER_URI, uri.toString())
                if (path != null) putString(KEY_LOCK_FOLDER_PATH, path) else remove(KEY_LOCK_FOLDER_PATH)
            } else {
                putString(KEY_FOLDER_URI, uri.toString())
                if (path != null) putString(KEY_FOLDER_PATH, path) else remove(KEY_FOLDER_PATH)
            }
        }
    }

    /** 应用内选择器直接用绝对路径保存，不再需要 SAF Uri。 */
    fun saveFolder(context: Context, absolutePath: String, lock: Boolean) {
        prefs(context).edit {
            if (lock) {
                putString(KEY_LOCK_FOLDER_PATH, absolutePath)
                remove(KEY_LOCK_FOLDER_URI)   // 清除旧 SAF Uri，避免歧义
            } else {
                putString(KEY_FOLDER_PATH, absolutePath)
                remove(KEY_FOLDER_URI)
            }
        }
    }
}
