package com.camring.ui.component

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * 自己画的两个线性图标。
 *
 * 为什么不引 material-icons-extended：那个包 10MB 起步，手表存储和首次启动都吃不消，
 * 而我们全 App 只需要相机和 Wi-Fi 两个 glyph。core 包里没有它们，所以手绘。
 */
object Glyphs {

    private fun builder(name: String) = ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    )

    private val stroke = SolidColor(Color.White)
    private val cap = StrokeCap.Round
    private val join = StrokeJoin.Round

    /** 相机：机身 + 镜头。 */
    val Camera: ImageVector by lazy {
        builder("CamRing.Camera").apply {
            path(
                stroke = stroke, strokeLineWidth = 1.7f,
                strokeLineCap = cap, strokeLineJoin = join,
            ) {
                moveTo(3.2f, 7.4f)
                lineTo(7.2f, 7.4f)
                lineTo(8.5f, 5.0f)
                lineTo(15.5f, 5.0f)
                lineTo(16.8f, 7.4f)
                lineTo(20.8f, 7.4f)
                curveTo(21.6f, 7.4f, 22f, 7.9f, 22f, 8.7f)
                lineTo(22f, 18.2f)
                curveTo(22f, 19.0f, 21.6f, 19.5f, 20.8f, 19.5f)
                lineTo(3.2f, 19.5f)
                curveTo(2.4f, 19.5f, 2f, 19.0f, 2f, 18.2f)
                lineTo(2f, 8.7f)
                curveTo(2f, 7.9f, 2.4f, 7.4f, 3.2f, 7.4f)
                close()
            }
            path(
                stroke = stroke, strokeLineWidth = 1.7f,
                strokeLineCap = cap, strokeLineJoin = join,
            ) {
                moveTo(8.7f, 13.2f)
                arcToRelative(3.3f, 3.3f, 0f, true, true, 6.6f, 0f)
                arcToRelative(3.3f, 3.3f, 0f, true, true, -6.6f, 0f)
                close()
            }
        }.build()
    }

    /** Wi-Fi：三弧 + 一点。 */
    val Wifi: ImageVector by lazy {
        builder("CamRing.Wifi").apply {
            path(
                stroke = stroke, strokeLineWidth = 1.7f,
                strokeLineCap = cap, strokeLineJoin = join,
            ) {
                moveTo(2.6f, 8.8f)
                curveTo(7.6f, 4.4f, 16.4f, 4.4f, 21.4f, 8.8f)
            }
            path(
                stroke = stroke, strokeLineWidth = 1.7f,
                strokeLineCap = cap, strokeLineJoin = join,
            ) {
                moveTo(5.7f, 12.4f)
                curveTo(9.2f, 9.4f, 14.8f, 9.4f, 18.3f, 12.4f)
            }
            path(
                stroke = stroke, strokeLineWidth = 1.7f,
                strokeLineCap = cap, strokeLineJoin = join,
            ) {
                moveTo(8.8f, 16.0f)
                curveTo(10.7f, 14.4f, 13.3f, 14.4f, 15.2f, 16.0f)
            }
            path(
                stroke = stroke, strokeLineWidth = 2.4f,
                strokeLineCap = cap, strokeLineJoin = join,
            ) {
                moveTo(12.0f, 19.4f)
                lineTo(12.02f, 19.4f)
            }
        }.build()
    }

    /** 图片：山与太阳，用于相册占位。 */
    val Image: ImageVector by lazy {
        builder("CamRing.Image").apply {
            path(
                stroke = stroke, strokeLineWidth = 1.7f,
                strokeLineCap = cap, strokeLineJoin = join,
            ) {
                moveTo(3.5f, 5.5f)
                lineTo(20.5f, 5.5f)
                curveTo(21.3f, 5.5f, 21.8f, 6.0f, 21.8f, 6.8f)
                lineTo(21.8f, 17.2f)
                curveTo(21.8f, 18.0f, 21.3f, 18.5f, 20.5f, 18.5f)
                lineTo(3.5f, 18.5f)
                curveTo(2.7f, 18.5f, 2.2f, 18.0f, 2.2f, 17.2f)
                lineTo(2.2f, 6.8f)
                curveTo(2.2f, 6.0f, 2.7f, 5.5f, 3.5f, 5.5f)
                close()
            }
            path(
                stroke = stroke, strokeLineWidth = 1.7f,
                strokeLineCap = cap, strokeLineJoin = join,
            ) {
                moveTo(8.4f, 9.6f)
                arcToRelative(1.3f, 1.3f, 0f, true, true, 2.6f, 0f)
                arcToRelative(1.3f, 1.3f, 0f, true, true, -2.6f, 0f)
                close()
            }
        }.build()
    }

    /** 参数：三条轨道 + 三个推子。取景页进参数表的入口。 */
    val Sliders: ImageVector by lazy {
        builder("CamRing.Sliders").apply {
            path(
                stroke = stroke, strokeLineWidth = 1.7f,
                strokeLineCap = cap, strokeLineJoin = join,
            ) {
                moveTo(4.0f, 7.0f)
                lineTo(20.0f, 7.0f)
            }
            path(
                stroke = stroke, strokeLineWidth = 1.7f,
                strokeLineCap = cap, strokeLineJoin = join,
            ) {
                moveTo(4.0f, 12.5f)
                lineTo(20.0f, 12.5f)
            }
            path(
                stroke = stroke, strokeLineWidth = 1.7f,
                strokeLineCap = cap, strokeLineJoin = join,
            ) {
                moveTo(4.0f, 18.0f)
                lineTo(20.0f, 18.0f)
            }
            path(
                stroke = stroke, strokeLineWidth = 1.7f,
                strokeLineCap = cap, strokeLineJoin = join,
            ) {
                moveTo(9.6f, 5.0f)
                lineTo(9.6f, 9.0f)
                moveTo(14.6f, 10.5f)
                lineTo(14.6f, 14.5f)
                moveTo(7.4f, 16.0f)
                lineTo(7.4f, 20.0f)
            }
        }.build()
    }

    /** 下载：一支下滑箭头 + 底座。预览页的「保存到手表」。 */
    val Download: ImageVector by lazy {
        builder("CamRing.Download").apply {
            path(
                stroke = stroke, strokeLineWidth = 1.7f,
                strokeLineCap = cap, strokeLineJoin = join,
            ) {
                moveTo(12.0f, 4.0f)
                lineTo(12.0f, 14.0f)
                moveTo(8.2f, 10.4f)
                lineTo(12.0f, 14.2f)
                lineTo(15.8f, 10.4f)
            }
            path(
                stroke = stroke, strokeLineWidth = 1.7f,
                strokeLineCap = cap, strokeLineJoin = join,
            ) {
                moveTo(5.0f, 18.4f)
                lineTo(19.0f, 18.4f)
            }
        }.build()
    }
}
