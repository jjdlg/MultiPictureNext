package com.multipicture.next.data

import android.content.Context
import android.net.Uri
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter

/**
 * 分区索引（磁盘分片 + 时间轮转）。
 *
 * 问题：42 万张图的 `ImageRef` 常驻内存约 100~200 MB，内存紧张时系统会回收壁纸进程，
 * 表现为「卡一下之后回到刚设壁纸时那张」。
 *
 * 做法：把整库按「图片位置」的稳定哈希切成 [SHARDS] 个分区，**一次遍历把每个分区写成
 * 一个小文件**（遍历过程中不常驻任何对象），运行时只把一个分区读进内存：
 * - 42 万 / 24 ≈ 1.75 万张每区，常驻不到 5 MB；
 * - 切区只是读一个文件（毫秒级），不需要重新遍历目录；
 * - 每个分区内部再按「洗牌袋」播放，一轮之内保证不重样。
 *
 * 分区文件格式（UTF-8，每行 `类型\t位置\t文件名\t修改时间`）：
 * - `F`：位置为绝对路径；
 * - `T`：位置为 SAF 文档 id（树 Uri 由调用方传入）。
 */
object ShardIndex {

    /** 分区数量：几万到几十万张都适用；分区越多单区越小、整库轮转越慢。 */
    const val SHARDS = 24

    private const val DIR_NAME = "shard_index"
    private const val META_NAME = "meta.txt"

    /** 稳定分区：同一条路径永远落到同一个分区（跨进程、跨版本一致）。 */
    fun shardOf(location: String): Int {
        var h = 0x811C9DC5.toInt()
        for (ch in location) {
            h = h xor ch.code
            h *= 0x01000193
        }
        return (h and 0x7FFFFFFF) % SHARDS
    }

    private fun dir(context: Context): File = File(context.filesDir, DIR_NAME).apply { mkdirs() }

    private fun shardFile(context: Context, shard: Int): File = File(dir(context), "s$shard.idx")

    /** 上次建索引的时间（毫秒）；-1 表示还没建过。 */
    fun builtAt(context: Context): Long {
        val f = File(dir(context), META_NAME)
        if (!f.exists()) return -1L
        return runCatching {
            f.bufferedReader(Charsets.UTF_8).use { r ->
                r.readLine()?.substringAfter('=')?.toLongOrNull() ?: -1L
            }
        }.getOrDefault(-1L)
    }

    fun isBuilt(context: Context): Boolean = builtAt(context) > 0L

    /** 建索引时统计到的图片总张数；-1 表示还没有索引。 */
    fun totalCount(context: Context): Int {
        val f = File(dir(context), META_NAME)
        if (!f.exists()) return -1
        return runCatching {
            f.bufferedReader(Charsets.UTF_8).useLines { lines ->
                lines.mapNotNull { it.substringAfter('=').toIntOrNull() }.lastOrNull() ?: -1
            }
        }.getOrDefault(-1)
    }

    /** 某个分区是否已有索引文件。 */
    fun hasShard(context: Context, shard: Int): Boolean =
        shard in 0 until SHARDS && shardFile(context, shard).length() > 0L

    /**
     * 全量遍历一次，把每张图按 [shardOf] 流式写入对应分区文件。
     *
     * 全程不保留 `ImageRef` 列表（峰值只有 24 个写缓冲），所以 42 万张也不会顶爆内存。
     * 返回 false 表示被取消、读不到图库或写盘失败。
     */
    fun build(
        context: Context,
        folderUri: Uri?,
        folderPath: String?,
        recursive: Boolean,
        isCancelled: () -> Boolean,
        onProgress: (Int) -> Unit = {},
    ): Boolean {
        val writers = arrayOfNulls<BufferedWriter>(SHARDS)
        var total = 0
        try {
            for (i in 0 until SHARDS) {
                writers[i] = BufferedWriter(
                    OutputStreamWriter(FileOutputStream(shardFile(context, i)), Charsets.UTF_8),
                    1 shl 16,
                )
            }
            val result = FolderScanner.scanStreaming(
                context = context,
                folderUri = folderUri,
                folderPath = folderPath,
                order = SortOrder.NAME,
                seed = 0L,
                recursive = recursive,
                isCancelled = isCancelled,
                onBatch = {},
                sink = { ref ->
                    val location = ref.indexLocation ?: return@scanStreaming
                    val shard = shardOf(location)
                    val w = writers[shard]
                    if (w != null) {
                        w.write(if (ref.isTreeRef) 'T'.code else 'F'.code)
                        w.write('\t'.code)
                        w.write(location)
                        w.write('\t'.code)
                        w.write(ref.name)
                        w.write('\t'.code)
                        w.write(ref.lastModified.toString())
                        w.write('\n'.code)
                    }
                    total++
                    if (total % 5000 == 0) onProgress(total)
                },
            )
            if (result !is ScanResult.Success) return false
            if (isCancelled()) return false
        } catch (_: Exception) {
            return false
        } finally {
            for (w in writers) runCatching { w?.close() }
        }
        runCatching {
            File(dir(context), META_NAME).writeText(
                "builtAt=${System.currentTimeMillis()}\ntotal=$total\n",
                Charsets.UTF_8,
            )
        }
        return total > 0
    }

    /** 读取一个分区，构造该区的图片列表。 */
    fun load(context: Context, shard: Int, tree: Uri?): ArrayList<ImageRef> {
        val out = ArrayList<ImageRef>(2048)
        val file = shardFile(context, shard)
        if (!file.exists()) return out
        runCatching {
            BufferedReader(InputStreamReader(FileInputStream(file), Charsets.UTF_8), 1 shl 16).use { r ->
                while (true) {
                    val line = r.readLine() ?: break
                    if (line.length < 6) continue
                    val tab1 = line.indexOf('\t')
                    if (tab1 <= 0) continue
                    val tab2 = line.indexOf('\t', tab1 + 1)
                    if (tab2 <= 0) continue
                    val tab3 = line.indexOf('\t', tab2 + 1)
                    if (tab3 <= 0) continue
                    val kind = line[0]
                    val location = line.substring(tab1 + 1, tab2)
                    val name = line.substring(tab2 + 1, tab3)
                    val modified = line.substring(tab3 + 1).toLongOrNull() ?: 0L
                    if (kind == 'T') {
                        if (tree != null) out += ImageRef(name, modified, null, tree, location)
                    } else {
                        out += ImageRef(name, modified, location, null, null)
                    }
                }
            }
        }
        return out
    }

    /** 清空全部分区文件（换图源 / 重建时用）。 */
    fun clear(context: Context) {
        runCatching { dir(context).listFiles()?.forEach { it.delete() } }
    }
}
