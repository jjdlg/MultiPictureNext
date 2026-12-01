package com.multipicture.next.ui.settings

import android.os.Environment
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.multipicture.next.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import androidx.compose.ui.input.nestedscroll.nestedScroll
import java.io.File

/** 一个目录项：文件对象、直接子目录数、直接图片数。 */
private data class DirEntry(
    val file: File,
    val subdirCount: Int,
    val imageCount: Int,
)

private val IMAGE_EXTENSIONS = setOf(
    "jpg", "jpeg", "png", "gif", "bmp", "webp", "heic", "heif", "avif",
)

/** 列出 [dir] 下当前层的子目录（跳过隐藏目录 / .nomedia 目录），并统计每个子目录的直接图片数。 */
private suspend fun listDirEntries(dir: File): List<DirEntry> = withContext(Dispatchers.IO) {
    val children = try { dir.listFiles() } catch (_: Exception) { null }
        ?: return@withContext emptyList()
    children
        .filter { f ->
            f.isDirectory
                && !f.name.startsWith(".")
                && !File(f, ".nomedia").exists()
        }
        .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        .map { sub ->
            val subChildren = try { sub.listFiles() } catch (_: Exception) { null }
            val subdirCount = subChildren?.count { it.isDirectory && !it.name.startsWith(".") } ?: 0
            val imgCount = subChildren?.count { it.isFile && it.extension.lowercase() in IMAGE_EXTENSIONS } ?: 0
            DirEntry(sub, subdirCount, imgCount)
        }
}

/** 统计 [dir] 本层的直接图片数（不递归）。 */
private suspend fun countImagesInDir(dir: File): Int = withContext(Dispatchers.IO) {
    try { dir.listFiles()?.count { it.isFile && it.extension.lowercase() in IMAGE_EXTENSIONS } ?: 0 }
    catch (_: Exception) { 0 }
}

/** 外部存储根目录（/storage/emulated/0）。 */
private fun externalRoot(): File =
    Environment.getExternalStorageDirectory() ?: File("/storage/emulated/0")

/**
 * 应用内文件夹选择器，全屏叠加在设置页之上。
 *
 * @param initialPath 上次选定的绝对路径（可空），用于定位起始目录。
 * @param onConfirm   用户点击「选择此文件夹」时回调选定的 [File]。
 * @param onDismiss   用户取消（返回键/「取消」按钮）时回调。
 */
@Composable
fun FolderPickerScreen(
    initialPath: String?,
    onConfirm: (File) -> Unit,
    onDismiss: () -> Unit,
) {
    // 起始目录：优先使用上次选定路径，否则回退到外部存储根目录
    val startDir = remember(initialPath) {
        if (initialPath != null) {
            val f = File(initialPath)
            when {
                f.isDirectory -> f
                f.parentFile?.isDirectory == true -> f.parentFile!!
                else -> externalRoot()
            }
        } else externalRoot()
    }

    var currentDir by remember { mutableStateOf(startDir) }
    var entries by remember { mutableStateOf<List<DirEntry>>(emptyList()) }
    var currentDirImageCount by remember { mutableStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    val scope = rememberCoroutineScope()

    // 重新加载目录内容
    LaunchedEffect(currentDir) {
        loading = true
        entries = listDirEntries(currentDir)
        currentDirImageCount = countImagesInDir(currentDir)
        loading = false
    }

    // 返回上级 / 收起选择器
    fun navigateUp() {
        val parent = currentDir.parentFile
        if (parent != null && currentDir != externalRoot()) {
            currentDir = parent
        } else {
            onDismiss()
        }
    }

    BackHandler { navigateUp() }

    val scrollBehavior = MiuixScrollBehavior()
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = stringResource(R.string.folder_picker_title),
                scrollBehavior = scrollBehavior,
                navigationIcon = {
                    Text(
                        text = "‹",
                        modifier = Modifier
                            .padding(start = 16.dp)
                            .clickable { navigateUp() },
                        style = MiuixTheme.textStyles.title1,
                        color = MiuixTheme.colorScheme.primary,
                    )
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = innerPadding.calculateTopPadding()),
        ) {
            // 当前路径面包屑
            Text(
                text = currentDir.absolutePath,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                maxLines = 2,
            )

            // 子目录列表
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .overScrollVertical()
                    .nestedScroll(scrollBehavior.nestedScrollConnection),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                overscrollEffect = null,
            ) {
                when {
                    loading -> item {
                        Text(
                            text = stringResource(R.string.folder_picker_loading),
                            modifier = Modifier.padding(16.dp),
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                    entries.isEmpty() -> item {
                        Text(
                            text = stringResource(R.string.folder_picker_no_subfolders),
                            modifier = Modifier.padding(16.dp),
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                    else -> items(entries, key = { it.file.absolutePath }) { entry ->
                        DirEntryRow(
                            entry = entry,
                            onClick = { currentDir = entry.file },
                        )
                    }
                }

                item { Spacer(Modifier.height(8.dp)) }
            }

            // 底部确认区域
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 8.dp),
                insideMargin = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Text(
                    text = stringResource(
                        R.string.folder_picker_current_summary,
                        currentDir.name,
                        currentDirImageCount,
                    ),
                    style = MiuixTheme.textStyles.body2,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(10.dp))
                Row(modifier = Modifier.fillMaxWidth()) {
                    TextButton(
                        text = stringResource(R.string.folder_picker_cancel),
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.textButtonColors(),
                    )
                    Spacer(Modifier.width(8.dp))
                    TextButton(
                        text = stringResource(R.string.folder_picker_select),
                        onClick = { onConfirm(currentDir) },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                    )
                }
            }

            Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
        }
    }
}

@Composable
private fun DirEntryRow(entry: DirEntry, onClick: () -> Unit) {
    val subtitle = buildString {
        if (entry.subdirCount > 0) append("${entry.subdirCount} 个子文件夹")
        if (entry.subdirCount > 0 && entry.imageCount > 0) append("  ·  ")
        if (entry.imageCount > 0) append("${entry.imageCount} 张图片")
        if (entry.subdirCount == 0 && entry.imageCount == 0) append("空目录")
    }
    ArrowPreference(
        title = entry.file.name,
        summary = subtitle,
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
    )
}
