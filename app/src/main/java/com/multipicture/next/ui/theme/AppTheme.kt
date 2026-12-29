package com.multipicture.next.ui.theme

import android.app.Activity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeColorSpec
import top.yukonga.miuix.kmp.theme.ThemeController

/**
 * 应用主题：Miuix（HyperOS 风格）。
 *
 * 取色使用系统 Monet 动态取色（Android 12+ 跟随壁纸主色，系统不支持时退回默认浅/深色），
 * 色板用 Spec2025；状态栏与导航栏图标深浅跟随应用当前主题，而不是只跟系统深浅设置走。
 */
@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val controller = remember {
        ThemeController(
            colorSchemeMode = ColorSchemeMode.MonetSystem,
            colorSpec = ThemeColorSpec.Spec2025,
        )
    }
    MiuixTheme(controller = controller) {
        val view = LocalView.current
        val isDark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
        if (!view.isInEditMode) {
            SideEffect {
                val window = (view.context as? Activity)?.window ?: return@SideEffect
                WindowCompat.getInsetsController(window, view).apply {
                    isAppearanceLightStatusBars = !isDark
                    isAppearanceLightNavigationBars = !isDark
                }
            }
        }
        content()
    }
}
