package com.multipicture.next.util

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.ContextCompat

/**
 * 存储访问权限工具。
 *
 * 原则：只按用户指定的文件夹原路径读取图片，不复制原图到私有目录，也不扫描全盘图库。
 * - API 26–29：READ_EXTERNAL_STORAGE 运行时权限即可按路径读取。
 * - API 30+：推荐“所有文件访问权限”（MANAGE_EXTERNAL_STORAGE），可读取任意文件夹中的任意图片文件。
 * - API 33+：备选 READ_MEDIA_IMAGES，仅能读取被系统识别为图片媒体的文件。
 */
object StorageAccess {

    enum class Level { NONE, MEDIA_IMAGES, ALL_FILES }

    fun level(context: Context): Level = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager() ->
            Level.ALL_FILES

        Build.VERSION.SDK_INT < Build.VERSION_CODES.R &&
            granted(context, Manifest.permission.READ_EXTERNAL_STORAGE) -> Level.ALL_FILES

        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            granted(context, Manifest.permission.READ_MEDIA_IMAGES) -> Level.MEDIA_IMAGES

        Build.VERSION.SDK_INT in Build.VERSION_CODES.R until Build.VERSION_CODES.TIRAMISU &&
            granted(context, Manifest.permission.READ_EXTERNAL_STORAGE) -> Level.MEDIA_IMAGES

        else -> Level.NONE
    }

    /** 是否走“所有文件访问权限”的系统设置页流程（Android 11+）。 */
    val usesAllFilesSettings: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    /** 运行时可申请的“仅图片”权限；Android 11+ 仍可作为不想授予所有文件权限时的备选。 */
    val mediaPermission: String
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_IMAGES
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }

    /** 打开本应用的“所有文件访问权限”设置页，失败时退回到全局列表页。 */
    fun openAllFilesSettings(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        val appPage = Intent(
            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
            Uri.fromParts("package", context.packageName, null),
        )
        val listPage = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
        return startSafely(context, appPage) || startSafely(context, listPage)
    }

    private fun granted(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private fun startSafely(context: Context, intent: Intent): Boolean = try {
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    }
}
