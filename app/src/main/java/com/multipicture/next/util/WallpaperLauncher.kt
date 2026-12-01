package com.multipicture.next.util

import android.app.Activity
import android.app.WallpaperManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import com.multipicture.next.wallpaper.MultiPictureWallpaperService

/**
 * “应用壁纸 / 重新应用壁纸”的跳转入口。
 *
 * 依次尝试四条路径，任一条真正拉起 Activity 就停止：
 * 1. 显式指定 AOSP 动态壁纸选择器 `com.android.wallpaper.livepicker/.LiveWallpaperActivity`；
 * 2. `WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER` + `EXTRA_LIVE_WALLPAPER_COMPONENT`（直达本服务的预览页）；
 * 3. `WallpaperManager.ACTION_LIVE_WALLPAPER_CHOOSER`（动态壁纸列表）；
 * 4. `Intent.ACTION_SET_WALLPAPER`（兜底的通用“设置壁纸”面板）。
 */
object WallpaperLauncher {

    /** AOSP 动态壁纸选择器所在的包 / Activity。 */
    private const val LIVE_PICKER_PACKAGE = "com.android.wallpaper.livepicker"
    private const val LIVE_PICKER_ACTIVITY = "$LIVE_PICKER_PACKAGE.LiveWallpaperActivity"

    fun isActive(context: Context): Boolean {
        val info = WallpaperManager.getInstance(context).wallpaperInfo ?: return false
        return info.packageName == context.packageName
    }

    /**
     * 拉起系统动态壁纸界面。
     *
     * @return true 表示已经成功 startActivity（不代表用户已经应用）；false 表示四条路径全部失败。
     */
    fun open(context: Context): Boolean {
        val component = ComponentName(context, MultiPictureWallpaperService::class.java)
        return start(context, livePickerIntent(component)) ||
            start(context, changeLiveWallpaperIntent(component)) ||
            start(context, Intent(WallpaperManager.ACTION_LIVE_WALLPAPER_CHOOSER)) ||
            start(context, Intent(Intent.ACTION_SET_WALLPAPER))
    }

    /** 路径 1：显式拉起 AOSP 选择器；顺带带上组件，部分 ROM 会直接进预览页。 */
    private fun livePickerIntent(component: ComponentName): Intent =
        Intent().apply {
            setComponent(ComponentName(LIVE_PICKER_PACKAGE, LIVE_PICKER_ACTIVITY))
            action = WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER
            putExtra(WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT, component)
        }

    /** 路径 2：标准的“为本组件设置动态壁纸”Intent。 */
    private fun changeLiveWallpaperIntent(component: ComponentName): Intent =
        Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER)
            .putExtra(WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT, component)

    private fun start(context: Context, intent: Intent): Boolean = try {
        // 从非 Activity 的 Context（如 Application）启动必须带 NEW_TASK，
        // 否则会抛 AndroidRuntimeException，这里统一补齐而不依赖调用方。
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    } catch (_: IllegalArgumentException) {
        // 极少数 ROM 会对隐式 Action 直接抛参数异常，同样降级处理。
        false
    }
}
