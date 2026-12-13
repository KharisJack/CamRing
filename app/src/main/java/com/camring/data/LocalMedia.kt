package com.camring.data

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import java.io.File
import java.util.Calendar

/**
 * 一条本地媒体（已经落在手表上的文件）。
 * 这里只描述本地文件，不掺任何相机端状态 —— P2 页的语义就是「我手上有什么」。
 */
data class MediaItem(
    val file: File,
    val displayName: String,
    val sizeBytes: Long,
    val isVideo: Boolean,
    val isLive: Boolean,
    val modifiedAt: Long,
) {
    val sizeText: String
        get() = when {
            sizeBytes >= 1024L * 1024L -> String.format("%.1f MB", sizeBytes / 1024.0 / 1024.0)
            else -> "${sizeBytes / 1024} KB"
        }
}

/**
 * 本地媒体仓库。
 *
 * 存放位置刻意选 app 私有目录（getExternalFilesDir）而不是 DCIM：
 * 1) ColorOS Watch 没有系统相册，写 DCIM 也没人能看到；
 * 2) 免掉运行时存储权限，手表上权限弹窗常被系统拦截；
 * 3) 卸载即清理，不留垃圾。
 * 需要分享到手机时再走 MediaStore / FileProvider 导出。
 */
object LocalMedia {

    private const val DIR_NAME = "CamRing"

    fun dir(context: Context): File {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        val d = File(base, DIR_NAME)
        if (!d.exists()) d.mkdirs()
        return d
    }

    fun list(context: Context): List<MediaItem> =
        dir(context).listFiles()
            ?.asSequence()
            ?.filter { it.isFile }
            ?.mapNotNull { toItem(it) }
            ?.sortedByDescending { it.modifiedAt }
            ?.toList()
            ?: emptyList()

    private fun toItem(f: File): MediaItem? {
        val n = f.name.lowercase()
        val isVideo = n.endsWith(".mp4") || n.endsWith(".mov") || n.endsWith(".3gp")
        val isImage = n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png")
        if (!isVideo && !isImage) return null
        // 合成后的实况照片统一以 _live 结尾，判定只看文件名，不读元数据（快）
        val isLive = isImage && (n.contains("_live") || n.contains("mvimg"))
        return MediaItem(f, f.name, f.length(), isVideo, isLive, f.lastModified())
    }

    /** 今日已导入张数 / 视频段数，供首页那一行战果使用。 */
    fun todayStats(context: Context): Pair<Int, Int> {
        val start = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        var photos = 0
        var videos = 0
        list(context).forEach { if (it.modifiedAt >= start) { if (it.isVideo) videos++ else photos++ } }
        return photos to videos
    }

    fun totalBytes(context: Context): Long = list(context).sumOf { it.sizeBytes }

    fun humanBytes(bytes: Long): String = when {
        bytes >= 1024L * 1024L * 1024L -> String.format("%.1f GB", bytes / 1024.0 / 1024 / 1024)
        bytes >= 1024L * 1024L -> String.format("%.1f MB", bytes / 1024.0 / 1024)
        else -> "${bytes / 1024} KB"
    }
}

/**
 * 设置项。
 *
 * ## 为什么每个字段都过一遍 `mutableStateOf`
 *
 * 之前这里是「直读 SharedPreferences」的普通类。P3 的开关点下去，
 * `settings.autoMotionPhoto = x` 改了 SP，但 Compose **不知道** ——
 * 这个类的字段不是 snapshot state，读它不形成订阅。
 * 更糟的是 [SettingsScreen] 的参数（同一个 settings 引用、同一批字符串、
 * remembered 的 lambda）在切换时全都没变，Compose 直接把整页跳过重组。
 * 用户看到的就是「开关点不动」，实际值已经写进去了，下次进页面又对了。
 *
 * 现在：字段是 snapshot state，读即订阅。写入同时落 SP。
 * 不依赖调用方手动 `settingsRev++` 去戳。
 */
class Settings(context: Context) {

    private val sp = context.applicationContext.getSharedPreferences("camring", Context.MODE_PRIVATE)

    private val sHost = mutableStateOf(sp.getString(KEY_HOST, DEFAULT_HOST) ?: DEFAULT_HOST)
    private val sMotion = mutableStateOf(sp.getBoolean(KEY_MOTION, true))
    private val sKeep = mutableStateOf(sp.getBoolean(KEY_KEEP, false))
    private val sLivePath = mutableStateOf(sp.getString(KEY_LIVE_PATH, "") ?: "")
    private val sAlbumLayout = mutableStateOf(sp.getString(KEY_ALBUM_LAYOUT, "LIST") ?: "LIST")
    private val sHaptics = mutableStateOf(sp.getBoolean(KEY_HAPTICS, true))
    private val sCrownSpeed = mutableStateOf(sp.getInt(KEY_CROWN_SPEED, 1))

    var cameraHost: String
        get() = sHost.value
        set(value) {
            sHost.value = value
            sp.edit().putString(KEY_HOST, value).apply()
        }

    var autoMotionPhoto: Boolean
        get() = sMotion.value
        set(value) {
            sMotion.value = value
            sp.edit().putBoolean(KEY_MOTION, value).apply()
        }

    var keepOriginalVideo: Boolean
        get() = sKeep.value
        set(value) {
            sKeep.value = value
            sp.edit().putBoolean(KEY_KEEP, value).apply()
        }

    /**
     * 上次打通的 RTSP 取景路径（`live`、`11`、`h264`…）。
     *
     * 相机固件的路径名没有规律，只能靠 DESCRIBE 挨个试。试中一次就记住，
     * 之后连上直接命中，省掉十几条请求 —— 这是「连接慢」里最容易被忽略的一段。
     */
    var livePath: String
        get() = sLivePath.value
        set(value) {
            sLivePath.value = value
            sp.edit().putString(KEY_LIVE_PATH, value).apply()
        }

    /**
     * 相机相册的默认排布（`LIST` / `GRID`）。
     *
     * 存字符串而不是存枚举下标：枚举以后加值、换顺序，老用户的选择不会串位。
     */
    var albumLayout: String
        get() = sAlbumLayout.value
        set(value) {
            sAlbumLayout.value = value
            sp.edit().putString(KEY_ALBUM_LAYOUT, value).apply()
        }

    /**
     * 触觉反馈总开关。
     *
     * 默认开 —— Wear 的交互几乎全靠这一下确认。关掉的人通常是在意耗电，
     * 那就必须让每一处都真的安静，不能有漏网的 `performHapticFeedback`。
     */
    var haptics: Boolean
        get() = sHaptics.value
        set(value) {
            sHaptics.value = value
            sp.edit().putBoolean(KEY_HAPTICS, value).apply()
        }

    /**
     * 表冠灵敏度档位：0 慢 / 1 标准 / 2 快。
     *
     * 表冠的「一格」由 `RotaryHub` 从事件节奏里自动量，但手感是主观的：
     * 同样一格，有人嫌滑得多、有人嫌转不动。与其反复调常量再打一次包，
     * 不如把它做成一个用户能自己改的档位。
     */
    var crownSpeed: Int
        get() = sCrownSpeed.value
        set(value) {
            val v = value.coerceIn(0, 2)
            sCrownSpeed.value = v
            sp.edit().putInt(KEY_CROWN_SPEED, v).apply()
        }

    /** 档位的中文名，设置页直接用。 */
    val crownSpeedLabel: String
        get() = when (crownSpeed) {
            0 -> "慢"
            2 -> "快"
            else -> "标准"
        }

    /** 点一下换下一档，循环 慢 → 标准 → 快 → 慢。 */
    fun cycleCrownSpeed() {
        crownSpeed = (crownSpeed + 1) % 3
    }

    companion object {
        private const val KEY_ALBUM_LAYOUT = "album_layout"
        private const val KEY_HOST = "camera_host"
        private const val KEY_MOTION = "auto_motion"
        private const val KEY_KEEP = "keep_video"
        private const val KEY_LIVE_PATH = "live_path"
        private const val KEY_HAPTICS = "haptics"
        private const val KEY_CROWN_SPEED = "crown_speed"
        /** 爱国者 / 杰理方案最常见的三个地址，默认取第一个 */
        const val DEFAULT_HOST = "192.168.1.1"
        val CANDIDATES = listOf("192.168.1.254", "192.168.1.1", "192.168.0.1", "192.72.1.1")
    }
}
