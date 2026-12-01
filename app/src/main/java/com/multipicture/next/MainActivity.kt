package com.multipicture.next

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableIntStateOf
import com.multipicture.next.ui.settings.SettingsScreen
import com.multipicture.next.ui.theme.AppTheme

/**
 * 设置主界面。既是桌面启动入口，也是系统壁纸选择器中的“设置”入口（见 res/xml/wallpaper.xml）。
 */
class MainActivity : ComponentActivity() {

    /** 每次回到前台自增，驱动界面重新读取权限、壁纸启用状态等系统侧状态。 */
    private val resumeTick = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            AppTheme {
                SettingsScreen(resumeTick = resumeTick.intValue)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        resumeTick.intValue++
    }
}
