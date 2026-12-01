package com.multipicture.next.data

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.util.ArrayDeque
import java.util.Locale
import kotlin.random.Random

/**
 * 文件夹中的一张图片。只记录原始位置（文件路径或 SAF 文档 id），从不复制原图。
 *
 * 20 万张量级下的内存约束：SAF 链路不为每张图持有完整 Uri 对象，
 * 只保存共享的树 Uri + 紧凑 docId，打开时再构造文档 Uri。
 */
class ImageRef(
    val name: String,
    val lastModified: Long,
    private val path: String?,
    private val tree: Uri?,
    private val docId: String?,
) {
    /**
     * 缓存键：位置 + 修改时间，文件被替换后会自动重新解码。
     *
     * 40 万张量级下这里只保存一个路径字符串（不再额外持有 `File` 对象——`File` 内部会再存一份
     * 等长的路径字符串），单张因此少约 200 字节，整库可省 60~80 MB 常驻内存。
     */
    val key: String = (path ?: (docId ?: tree.toString())) + "@" + lastModified

    /**
     * 分区索引用的“位置”：File 链路是绝对路径，SAF 链路是文档 id。
     *
     * 两者都能在没有 `ContentResolver` 的情况下落盘并重建出等价的 [ImageRef]。
     */
    val indexLocation: String?
        get() = path ?: docId

    /** 是否走 SAF 树（分区索引落盘后需要原样带上 `tree` 才能重建）。 */
    val isTreeRef: Boolean
        get() = tree != null && docId != null

    fun open(context: Context): InputStream? = when {
        path != null -> FileInputStream(File(path))
        tree != null && docId != null ->
            context.contentResolver.openInputStream(
                DocumentsContract.buildDocumentUriUsingTree(tree, docId),
            )
        else -> null
    }
}

/** 扫描结果。 */
sealed interface ScanResult {
    data object NotConfigured : ScanResult
    data object Unreadable : ScanResult
    data object Empty : ScanResult
    data class Success(val images: List<ImageRef>, val viaFilePath: Boolean) : ScanResult
}

/**
 * 流式目录扫描：边扫边回调，第一张图片立即交付，不等全量扫完。
 *
 * - File 链路（有存储权限且树 Uri 可换算成真实路径）：迭代遍历，递归子目录；
 * - SAF 链路（持久授权，无需存储权限）：逐目录查询，递归子文档；
 * - 两条链路都跳过 "." 开头的隐藏目录与含 .nomedia 的目录；
 * - [onBatch] 在调用者（工作）线程同步执行；批次：首张立即，之后每 [BATCH_SIZE] 张一批；
 * - 扫描完成后按 [order] 排序并以 [ScanResult.Success] 返回（含完整排好序的列表）；
 * - [isCancelled] 在每个目录边界检查，返回 true 时立即结束（已发现结果仍会返回）。
 */
object FolderScanner {

    private const val BATCH_SIZE = 256

    private val IMAGE_EXTENSIONS = setOf(
        "jpg", "jpeg", "png", "webp", "bmp", "gif", "heic", "heif", "avif",
    )

    /** 同步整批扫描（等价于流式版本收完全部批次后的最终结果）。 */
    fun scan(
        context: Context,
        folderUri: Uri?,
        folderPath: String?,
        order: SortOrder,
        seed: Long,
        recursive: Boolean = true,
    ): ScanResult = scanStreaming(
        context, folderUri, folderPath, order, seed, recursive,
        isCancelled = { false },
        onBatch = {},
    )

    /**
     * 轻量图片计数：只统计目录中的图片文件数量，**不创建 ImageRef 对象**。
     *
     * 专为设置页摘要使用，避免 20 万张图触发 OOM。
     * [onProgress] 以累计计数（增量更新）在工作线程同步回调；
     * [isCancelled] 在每个目录边界检查，返回 true 时停止。
     * 返回最终计数（已取消时为截止时已计的数量）。
     */
    fun countStreaming(
        context: Context,
        folderUri: Uri?,
        folderPath: String?,
        recursive: Boolean,
        isCancelled: () -> Boolean,
        onProgress: (count: Int) -> Unit,
    ): Int {
        if (folderUri == null && folderPath == null) return 0
        val viaFile = folderPath != null && canListByFile(folderPath)
        var total = 0
        if (viaFile) {
            countByFile(folderPath!!, recursive, isCancelled) { n -> total += n; onProgress(total) }
            // 如果 File 链路无法列出文件（无权限），退回 SAF
            if (total == 0 && folderUri != null) {
                countByTree(context, folderUri, recursive, isCancelled) { n -> total += n; onProgress(total) }
            }
        } else if (folderUri != null) {
            countByTree(context, folderUri, recursive, isCancelled) { n -> total += n; onProgress(total) }
        }
        return total
    }

    private fun countByFile(
        rootPath: String,
        recursive: Boolean,
        isCancelled: () -> Boolean,
        onDirCount: (Int) -> Unit,
    ) {
        val stack = ArrayDeque<File>()
        stack.add(File(rootPath))
        while (stack.isNotEmpty()) {
            if (isCancelled()) return
            val dir = stack.removeFirst()
            val entries = dir.listFiles() ?: continue
            var hasNomedia = false
            for (f in entries) { if (f.name == ".nomedia") { hasNomedia = true; break } }
            if (hasNomedia) continue
            var dirCount = 0
            for (f in entries) {
                when {
                    f.name.startsWith(".") -> {}
                    f.isFile && isImageName(f.name) -> dirCount++
                    f.isDirectory && recursive -> stack.addLast(f)
                }
            }
            if (dirCount > 0) onDirCount(dirCount)
        }
    }

    private fun countByTree(
        context: Context,
        treeUri: Uri,
        recursive: Boolean,
        isCancelled: () -> Boolean,
        onDirCount: (Int) -> Unit,
    ) {
        try {
            val rootId = DocumentsContract.getTreeDocumentId(treeUri)
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
            )
            val stack = ArrayDeque<String>()
            stack.add(rootId)
            while (stack.isNotEmpty()) {
                if (isCancelled()) return
                val dirId = stack.removeFirst()
                val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, dirId)
                context.contentResolver.query(children, projection, null, null, null)?.use { c ->
                    var hasNomedia = false
                    while (c.moveToNext()) { if (c.getString(1) == ".nomedia") { hasNomedia = true; break } }
                    if (hasNomedia) return@use
                    c.moveToPosition(-1)
                    var dirCount = 0
                    val dirs = ArrayList<String>()
                    while (c.moveToNext()) {
                        if (isCancelled()) return
                        val id = c.getString(0) ?: continue
                        val name = c.getString(1) ?: continue
                        val mime = c.getString(2).orEmpty()
                        if (name.startsWith(".")) continue
                        when {
                            mime == DocumentsContract.Document.MIME_TYPE_DIR -> if (recursive) dirs += id
                            mime.startsWith("image/") || isImageName(name) -> dirCount++
                        }
                    }
                    if (dirCount > 0) onDirCount(dirCount)
                    for (d in dirs) stack.addLast(d)
                }
            }
        } catch (_: SecurityException) {
        } catch (_: IllegalArgumentException) {
        }
    }

    fun scanStreaming(
        context: Context,
        folderUri: Uri?,
        folderPath: String?,
        order: SortOrder,
        seed: Long,
        recursive: Boolean,
        isCancelled: () -> Boolean,
        onBatch: (List<ImageRef>) -> Unit,
        sink: ((ImageRef) -> Unit)? = null,
    ): ScanResult {
        if (folderUri == null && folderPath == null) return ScanResult.NotConfigured

        val viaFile = folderPath != null && canListByFile(folderPath)
        val all = ArrayList<ImageRef>(1024)
        var count = 0
        val batcher = Batcher(BATCH_SIZE, onBatch, isCancelled)
        // sink 模式下不保留整库列表（分区索引就是靠这个把 42 万张的常驻内存降到几乎为零）
        val emit: (ImageRef) -> Unit = { ref ->
            count++
            if (sink != null) sink(ref) else all += ref
            batcher.add(ref)
        }

        val cancelled = when {
            viaFile -> walkByFile(folderPath!!, recursive, emit, batcher)
            folderUri != null -> {
                if (!walkByTree(context, folderUri, recursive, emit, batcher)) {
                    return ScanResult.Unreadable
                }
                false
            }
            else -> return ScanResult.Unreadable
        }
        batcher.flush()

        // File 链路列举失败（无权限）时退回 SAF
        if (!cancelled && count == 0 && viaFile && folderUri != null) {
            if (!walkByTree(context, folderUri, recursive, emit, batcher)) return ScanResult.Unreadable
            batcher.flush()
            if (count == 0) return ScanResult.Empty
            return ScanResult.Success(if (sink != null) emptyList() else sort(all, order, seed), false)
        }

        if (count == 0 && !cancelled) return ScanResult.Empty
        return ScanResult.Success(if (sink != null) emptyList() else sort(all, order, seed), viaFile)
    }

    private fun canListByFile(path: String): Boolean = File(path).listFiles() != null

    /** 把 SAF 树 Uri（externalstorage provider）换算成真实路径，用于设置页展示与 File 直读。 */
    fun treeUriToPath(treeUri: Uri): String? {
        if (treeUri.authority != "com.android.externalstorage.documents") return null
        val docId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: return null
        val volume = docId.substringBefore(':')
        val relative = docId.substringAfter(':', "")
        val root = if (volume.equals("primary", ignoreCase = true)) {
            @Suppress("DEPRECATION")
            Environment.getExternalStorageDirectory().absolutePath
        } else {
            "/storage/$volume"
        }
        return if (relative.isEmpty()) root else "$root/$relative"
    }

    private fun isImageName(name: String): Boolean =
        name.substringAfterLast('.', "").lowercase(Locale.ROOT) in IMAGE_EXTENSIONS

    /**
     * File 递归遍历（迭代栈，避免超深目录递归溢出）。
     * 返回 true 表示因 [isCancelled] 提前结束。
     */
    private fun walkByFile(
        rootPath: String,
        recursive: Boolean,
        emit: (ImageRef) -> Unit,
        batcher: Batcher,
    ): Boolean {
        val stack = ArrayDeque<File>()
        stack.add(File(rootPath))
        while (stack.isNotEmpty()) {
            if (batcher.isCancelled()) return true
            val dir = stack.removeFirst()
            val entries = dir.listFiles() ?: continue
            var hasNomedia = false
            for (f in entries) {
                if (f.name == ".nomedia") { hasNomedia = true; break }
            }
            if (hasNomedia) continue
            for (f in entries) {
                when {
                    f.name.startsWith(".") -> {}
                    f.isFile && isImageName(f.name) -> {
                        emit(ImageRef(f.name, f.lastModified(), f.absolutePath, null, null))
                    }
                    f.isDirectory && recursive -> stack.addLast(f)
                }
            }
        }
        return false
    }

    /**
     * SAF 递归遍历（迭代栈）。返回 false 表示授权失效 / 查询失败。
     */
    private fun walkByTree(
        context: Context,
        treeUri: Uri,
        recursive: Boolean,
        emit: (ImageRef) -> Unit,
        batcher: Batcher,
    ): Boolean = try {
        val rootId = DocumentsContract.getTreeDocumentId(treeUri)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        val stack = ArrayDeque<String>()
        stack.add(rootId)
        while (stack.isNotEmpty()) {
            if (batcher.isCancelled()) return true
            val dirId = stack.removeFirst()
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, dirId)
            context.contentResolver.query(children, projection, null, null, null)?.use { c ->
                // 第一遍：检查 .nomedia
                var hasNomedia = false
                while (c.moveToNext()) {
                    if (c.getString(1) == ".nomedia") { hasNomedia = true; break }
                }
                if (hasNomedia) return@use
                // 第二遍：收集图片与子目录
                c.moveToPosition(-1)
                val dirs = ArrayList<String>()
                while (c.moveToNext()) {
                    if (batcher.isCancelled()) return true
                    val id = c.getString(0) ?: continue
                    val name = c.getString(1) ?: continue
                    val mime = c.getString(2).orEmpty()
                    if (name.startsWith(".")) continue
                    when {
                        mime == DocumentsContract.Document.MIME_TYPE_DIR -> if (recursive) dirs += id
                        mime.startsWith("image/") || isImageName(name) -> {
                            val lastMod = if (c.isNull(3)) 0L else c.getLong(3)
                            emit(ImageRef(name, lastMod, null, treeUri, id))
                        }
                    }
                }
                for (d in dirs) stack.addLast(d)
            }
        }
        true
    } catch (_: SecurityException) {
        false
    } catch (_: IllegalArgumentException) {
        false
    }

    /**
     * 批次发射器：首张立即交付，之后凑满 [batchSize] 张再交付。
     * 调用者在扫描结束后必须调用 [flush] 以确保最后一批不丢失。
     */
    private class Batcher(
        private val batchSize: Int,
        private val onBatch: (List<ImageRef>) -> Unit,
        val isCancelled: () -> Boolean,
    ) {
        private val buffer = ArrayList<ImageRef>(batchSize)
        private var total = 0

        fun add(ref: ImageRef) {
            buffer.add(ref)
            total++
            // 首张立即交付；之后每满一批交付
            if (total == 1 || buffer.size >= batchSize) flush()
        }

        fun flush() {
            if (buffer.isEmpty()) return
            onBatch(ArrayList(buffer))
            buffer.clear()
        }
    }

    private fun sort(list: List<ImageRef>, order: SortOrder, seed: Long): List<ImageRef> {
        val byName = list.sortedWith { a, b -> naturalCompare(a.name, b.name) }
        return when (order) {
            SortOrder.NAME -> byName
            SortOrder.MODIFIED -> byName.sortedByDescending { it.lastModified }
            SortOrder.RANDOM -> byName.shuffled(Random(seed))
        }
    }

    /** 自然排序：img2 排在 img10 之前，忽略大小写。 */
    private fun naturalCompare(a: String, b: String): Int {
        var i = 0; var j = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]; val cb = b[j]
            if (ca.isDigit() && cb.isDigit()) {
                val si = i; val sj = j
                while (i < a.length && a[i].isDigit()) i++
                while (j < b.length && b[j].isDigit()) j++
                val na = a.substring(si, i).trimStart('0')
                val nb = b.substring(sj, j).trimStart('0')
                if (na.length != nb.length) return na.length - nb.length
                val cmp = na.compareTo(nb)
                if (cmp != 0) return cmp
            } else {
                val cmp = ca.lowercaseChar().compareTo(cb.lowercaseChar())
                if (cmp != 0) return cmp
                i++; j++
            }
        }
        return (a.length - i) - (b.length - j)
    }
}
