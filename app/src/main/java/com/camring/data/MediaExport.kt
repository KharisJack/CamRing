package com.camring.data

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import java.io.File

/**
 * 把手表私有目录里的照片落到系统相册，并支持调起系统分享。
 *
 * <p>为什么必须走 MediaStore：`LocalMedia` 的文件在 `getExternalFilesDir` 下，
 * 属于应用私有区，其他 App 和电脑的 MTP 都看不见。手表上没有"文件管理器"这种出口，
 * 写进 `Pictures/CamRing` 是这台机器上唯一能让照片出现在第三方相册里的办法。
 *
 * <p>Android 10+ 用 `RELATIVE_PATH` + `IS_PENDING`，不需要任何存储权限；
 * Android 8/9 走 `WRITE_EXTERNAL_STORAGE`。
 */
object MediaExport {

    private const val TAG = "MediaExport"
    private const val ALBUM = "CamRing"

    /**
     * 按扩展名挑相册：视频进 `Movies/CamRing`，其余进 `Pictures/CamRing`。
     *
     * 之前视频也走 [export]，被当成 `image/jpeg` 塞进 Pictures —— 系统相册
     * 要么不认，要么当坏图。相机相册里的 MP4 传到手表后「存了但打不开」
     * 有一半是这里造成的。
     */
    fun exportAuto(context: Context, file: File): Uri? {
        val name = file.name.lowercase()
        val isVideo = name.endsWith(".mp4") || name.endsWith(".mov") ||
            name.endsWith(".3gp") || name.endsWith(".mkv")
        return if (isVideo) exportVideo(context, file) else export(context, file)
    }

    private fun exportVideo(context: Context, file: File): Uri? {
        if (!file.exists() || file.length() <= 0) return null
        return runCatching {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, file.name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.DATE_TAKEN, System.currentTimeMillis())
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(
                        MediaStore.Video.Media.RELATIVE_PATH,
                        "${Environment.DIRECTORY_MOVIES}/$ALBUM"
                    )
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
            }
            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: return null
            resolver.openOutputStream(uri)?.use { out ->
                file.inputStream().use { it.copyTo(out) }
            } ?: run {
                resolver.delete(uri, null, null)
                return null
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                values.clear()
                values.put(MediaStore.Video.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            }
            uri
        }.onFailure {
            Log.w(TAG, "视频导出失败: ${it.message}")
        }.getOrNull()
    }

    /**
     * 写进 `Pictures/CamRing`。
     *
     * @return 成功时返回 MediaStore 的 content Uri（可直接用于分享），失败返回 null。
     */
    fun export(context: Context, file: File): Uri? {
        if (!file.exists() || file.length() <= 0) return null

        return runCatching {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, file.name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.DATE_TAKEN, System.currentTimeMillis())
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(
                        MediaStore.Images.Media.RELATIVE_PATH,
                        "${Environment.DIRECTORY_PICTURES}/$ALBUM"
                    )
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
            }

            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: return null

            resolver.openOutputStream(uri)?.use { out ->
                file.inputStream().use { it.copyTo(out) }
            } ?: run {
                resolver.delete(uri, null, null)
                return null
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            }
            uri
        }.onFailure {
            Log.w(TAG, "导出失败: ${it.message}")
        }.getOrNull()
    }

    /**
     * 把纯文本写成可被其他应用读到的文件（诊断日志用）。
     *
     * 走 `MediaStore.Downloads`：手表上没有文件管理器，写进应用私有目录等于丢了；
     * 放进「下载/CamRing」后，MTP、自带的文件浏览、分享面板都能找到它。
     */
    fun exportText(context: Context, name: String, content: String): Uri? {
        return runCatching {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(
                        MediaStore.MediaColumns.RELATIVE_PATH,
                        "${Environment.DIRECTORY_DOWNLOADS}/$ALBUM"
                    )
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: return null
            resolver.openOutputStream(uri)?.use { out ->
                out.write(content.toByteArray(Charsets.UTF_8))
            } ?: run {
                resolver.delete(uri, null, null)
                return null
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            }
            uri
        }.onFailure {
            Log.w(TAG, "导出文本失败: ${it.message}")
        }.getOrNull()
    }

    /**
     * 调起系统分享面板。
     *
     * 传入的是 MediaStore 的 content Uri —— 它本身可被其他应用读，
     * 再配合 `FLAG_GRANT_READ_URI_PERMISSION` 就够，不需要自己搭 FileProvider。
     *
     * @return false 表示这台设备上没有可接收分享的应用（表上很常见）。
     */
    fun share(context: Context, uri: Uri, mime: String = "image/jpeg"): Boolean {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        // 先探一下有没有接收方，避免弹出一个空面板
        if (send.resolveActivity(context.packageManager) == null) {
            Log.w(TAG, "没有可用的分享目标")
            return false
        }
        val chooser = Intent.createChooser(send, "分享照片").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return runCatching {
            context.startActivity(chooser)
            true
        }.onFailure {
            Log.w(TAG, "分享失败: ${it.message}")
        }.getOrDefault(false)
    }
}
