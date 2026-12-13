package com.camring.data

/**
 * 相机端的文件（还在相机存储卡里，没进手表）。
 * 与 [MediaItem] 刻意分开：一个是「别人有什么」，一个是「我有什么」，
 * 混成一个类型会让 P2 的语义变脏。
 */
data class CameraFile(
    val name: String,
    val sizeBytes: Long,
    val isVideo: Boolean,
    val isLive: Boolean,
    val downloadUrl: String,
    /** 缩略图地址候选（cmd=4003 的几种写法 + 原图兜底，按命中率排序）。 */
    val thumbUrls: List<String> = emptyList(),
    /** 实况的配套视频；普通图/视频为 null */
    val liveVideoUrl: String? = null,
) {
    /** 首选缩略图地址；空表示没有。 */
    val thumbUrl: String get() = thumbUrls.firstOrNull().orEmpty()

    val sizeText: String
        get() = when {
            sizeBytes >= 1024L * 1024L -> String.format("%.1f MB", sizeBytes / 1024.0 / 1024.0)
            else -> "${sizeBytes / 1024} KB"
        }
}

enum class FileFilter(val label: String) {
    ALL("全部"), PHOTO("照片"), VIDEO("视频");

    fun match(f: CameraFile): Boolean = when (this) {
        ALL -> true
        PHOTO -> !f.isVideo
        VIDEO -> f.isVideo
    }
}
