package com.camring.data

import android.content.Context
import android.os.Build
import com.camring.BuildConfig
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 常驻运行日志。
 *
 * ## 为什么要有它
 *
 * 之前诊断报告是「点一下才生成」的：点进协议页、点导出，才把当下那一瞬间抓下来。
 * 但真机上最需要看的东西**恰恰发生在点导出之前** —— 建连那几秒、列表翻页、
 * 554 的 RTSP 握手。等连上了再回去点导出，连接过程早就过去了，什么都抓不到。
 *
 * 所以改成：**App 一启动就开文件，之后每一条协议请求/响应、每一次状态变化都落盘**。
 * 用户任何时候点导出，拿到的都是完整的这一次会话，而不是最后一帧快照。
 *
 * ## 落盘策略
 *
 * - 单文件追加，每行 flush。手表上日志量很小（一次连接几百行），
 *   换来的是「崩溃/被杀也留得住最后一行」，值得。
 * - 超过 [ROTATE_BYTES] 轮转成 `camring.1.log`，只留 [KEEP_FILES] 份，
 *   不会把 32G 的手表塞满。
 * - 位置在 `filesDir/logs/`，私有目录，不需要任何权限。
 *
 * ## 与「清理缓存」的关系
 *
 * P3 的「清理缓存」直接调 [clear]，把 logs 目录整个清空。所以日志**只在用户
 * 明确清理时才消失**，不会因为切页、杀进程而丢。
 */
object CamLog {

    private const val MAX_MEM = 500

    /** 单文件上限。超过就轮转，别让一个文件长到几十兆。 */
    private const val ROTATE_BYTES = 1_000_000L

    private const val KEEP_FILES = 4

    private const val FILE_NAME = "camring.log"

    private val lock = Any()

    /** 最近若干行，给「协议回包」页直接看，不用读盘。 */
    private val mem = ArrayDeque<String>()

    private var dir: File? = null

    private var writer: BufferedWriter? = null

    private val timeFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    private val dateFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

    /** 进程启动时间，用于报告里算「距启动多久」。 */
    private val startedAt = System.currentTimeMillis()

    fun init(context: Context) {
        synchronized(lock) {
            if (dir != null) return
            val d = File(context.applicationContext.filesDir, "logs")
            runCatching { d.mkdirs() }
            dir = d
            rotateIfNeeded(d)
            openWriter(d)
            write(
                "===== 启动 ${dateFmt.format(Date())} · ${Build.MODEL} / Android " +
                    "${Build.VERSION.RELEASE} / ${Build.SUPPORTED_ABIS.joinToString(",")} · " +
                    "App ${BuildConfig.VERSION_NAME}(${BuildConfig.VERSION_CODE}) ====="
            )
        }
    }

    private fun openWriter(d: File) {
        runCatching {
            writer?.close()
            writer = BufferedWriter(
                OutputStreamWriter(FileOutputStream(File(d, FILE_NAME), true), Charsets.UTF_8)
            )
        }.onFailure { writer = null }
    }

    /** 大文件先改名，保证每次启动写的都是一个小文件。 */
    private fun rotateIfNeeded(d: File) {
        val f = File(d, FILE_NAME)
        if (!f.exists() || f.length() < ROTATE_BYTES) return
        // camring.3 删掉，.2→.3，.1→.2，当前→.1
        File(d, "$FILE_NAME.${KEEP_FILES - 1}").delete()
        for (i in (KEEP_FILES - 2) downTo 1) {
            val from = File(d, "$FILE_NAME.$i")
            if (from.exists()) from.renameTo(File(d, "$FILE_NAME.${i + 1}"))
        }
        f.renameTo(File(d, "$FILE_NAME.1"))
    }

    private fun write(line: String) {
        synchronized(lock) {
            mem.addLast(line)
            while (mem.size > MAX_MEM) mem.removeFirst()
            val w = writer ?: return
            runCatching {
                w.write(line)
                w.write("\n")
                w.flush()
            }
        }
    }

    fun d(tag: String, msg: String) {
        write("${timeFmt.format(Date())} $tag: $msg")
    }

    /** 一段的新标题，用空行隔开，报告里一眼能看出阶段。 */
    fun section(title: String) {
        write("")
        write("──── $title ── ${timeFmt.format(Date())} ────")
    }

    /**
     * 一条 hfs 请求的结果。
     *
     * 只留 body 的前 [head] 个字符并把换行压成 `⏎`：XML 原样落盘会把文件
     * 撑得很大，而诊断需要的只是「哪个标签、什么 status」。
     */
    fun http(path: String, code: Int, ms: Long, len: Int, body: String, head: Int = 240) {
        val flat = body.replace("\r", "").replace("\n", "⏎")
        write("${timeFmt.format(Date())} HTTP $code ${ms}ms ${len}B $path")
        if (flat.isNotBlank()) write("    ↳ ${flat.take(head)}")
    }

    fun raw(tag: String, text: String) {
        write("${timeFmt.format(Date())} $tag | $text")
    }

    fun tail(maxLines: Int = MAX_MEM): List<String> = synchronized(lock) { mem.toList().takeLast(maxLines) }

    fun dirPath(): String = dir?.absolutePath ?: "（未初始化）"

    fun files(): List<File> {
        val d = dir ?: return emptyList()
        return d.listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() } ?: emptyList()
    }

    fun bytes(): Long = files().sumOf { it.length() }

    fun sizeText(): String {
        val b = bytes()
        return when {
            b >= 1024 * 1024 -> String.format(Locale.US, "%.1f MB", b / 1024.0 / 1024.0)
            b >= 1024 -> "${b / 1024} KB"
            else -> "$b B"
        }
    }

    /** 读文件末尾若干字符，导出报告用。 */
    fun readTail(maxChars: Int = 400_000): String {
        val f = files().firstOrNull() ?: return ""
        return runCatching {
            val len = f.length()
            val start = if (len > maxChars) len - maxChars else 0L
            java.io.RandomAccessFile(f, "r").use { raf ->
                raf.seek(start)
                val buf = ByteArray((len - start).toInt())
                raf.readFully(buf)
                String(buf, Charsets.UTF_8)
            }
        }.getOrDefault("")
    }

    /**
     * 清空全部日志，返回释放的字节数。
     *
     * P3「清理缓存」调用它。清完立刻重开 writer，后续日志照常写 ——
     * 用户清的是历史，不是把功能关掉。
     */
    fun clear(): Long {
        synchronized(lock) {
            val d = dir ?: return 0
            val freed = files().sumOf { it.length() }
            runCatching { writer?.close() }
            writer = null
            runCatching { d.listFiles()?.forEach { it.delete() } }
            mem.clear()
            openWriter(d)
            write("===== 日志已清理 ${dateFmt.format(Date())}（释放 $freed 字节）=====")
            return freed
        }
    }

    fun uptimeText(): String {
        val s = (System.currentTimeMillis() - startedAt) / 1000
        return if (s < 60) "${s}s" else "${s / 60}m${s % 60}s"
    }
}
