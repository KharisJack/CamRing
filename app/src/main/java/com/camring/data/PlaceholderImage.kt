package com.camring.data

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import java.io.File

/**
 * 占位照片生成器。
 *
 * 相机链路没接上之前，相册、看图、删除、实况合成这些流程都需要**真实的 JPEG 文件**
 * 才能跑通（BitmapFactory 解码、EXIF、文件大小、删除回写都要走一遍）。
 * 所以这里按种子画一张有层次感的伪风景，而不是塞纯色块 —— 纯色块看不出
 * 缩略图裁切、圆角、暗角对比度这些问题。
 *
 * 同一个种子永远画出同一张图，方便截图比对。
 */
object PlaceholderImage {

    private val palettes = listOf(
        intArrayOf(0xFF1B2B45.toInt(), 0xFF3D5470.toInt(), 0xFFD9A06A.toInt(), 0xFF2A1F18.toInt()),
        intArrayOf(0xFF25404A.toInt(), 0xFF4F7D86.toInt(), 0xFFA9C0A0.toInt(), 0xFF16211C.toInt()),
        intArrayOf(0xFF3D3448.toInt(), 0xFF7A5C72.toInt(), 0xFFC79A8E.toInt(), 0xFF241C22.toInt()),
        intArrayOf(0xFF2B2F1E.toInt(), 0xFF5C6B3A.toInt(), 0xFFE0C27A.toInt(), 0xFF1A1A10.toInt()),
    )

    fun render(seed: Int, width: Int = 720, height: Int = 540): Bitmap {
        val colors = palettes[((seed % palettes.size) + palettes.size) % palettes.size]
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        paint.shader = LinearGradient(
            0f, 0f, width.toFloat(), height.toFloat(),
            colors, null, Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)

        // 山脊：两层，远处淡、近处重，制造纵深
        paint.shader = null
        paint.color = Color.argb(110, 12, 10, 8)
        canvas.drawPath(
            Path().apply {
                moveTo(0f, height * 0.66f)
                cubicTo(
                    width * 0.18f, height * 0.52f,
                    width * 0.34f, height * 0.78f,
                    width * 0.52f, height * 0.66f,
                )
                cubicTo(
                    width * 0.72f, height * 0.54f,
                    width * 0.86f, height * 0.72f,
                    width.toFloat(), height * 0.60f,
                )
                lineTo(width.toFloat(), height.toFloat())
                lineTo(0f, height.toFloat())
                close()
            },
            paint,
        )

        paint.color = Color.argb(190, 8, 7, 6)
        canvas.drawPath(
            Path().apply {
                moveTo(0f, height * 0.82f)
                cubicTo(
                    width * 0.24f, height * 0.70f,
                    width * 0.42f, height * 0.92f,
                    width * 0.62f, height * 0.78f,
                )
                cubicTo(
                    width * 0.80f, height * 0.66f,
                    width * 0.90f, height * 0.86f,
                    width.toFloat(), height * 0.76f,
                )
                lineTo(width.toFloat(), height.toFloat())
                lineTo(0f, height.toFloat())
                close()
            },
            paint,
        )

        // 一个柔和的太阳，给画面一个明确的高光点
        paint.color = Color.argb(150, 255, 236, 200)
        canvas.drawCircle(width * 0.74f, height * 0.24f, width * 0.055f, paint)

        return bmp
    }

    fun save(file: File, bitmap: Bitmap, quality: Int = 88) {
        file.parentFile?.mkdirs()
        java.io.FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
        }
    }
}
