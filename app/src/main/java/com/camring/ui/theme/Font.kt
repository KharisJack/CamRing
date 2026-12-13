package com.camring.ui.theme

import android.graphics.Typeface
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight

/**
 * 字体：直接用系统注册的 OPPO Sans，不打包任何 ttf。
 *
 * ColorOS 把字族注册在系统字体配置里，按**裸字族名**就能解析：
 *   - `oppo_fonts`        常规字重
 *   - `oppo_fonts_medium` 中黑
 *
 * 依据：ColorOS 内置 APK 全部只在 theme 里写 `android:fontFamily="oppo_fonts"`，
 * 自身 `res/font` 里并没有该字族的定义，说明字体来自系统而非打包。
 *
 * ## 字重按层级分配，不再全站中黑
 *
 * v2.3 为了「别太细」把全站换成了中黑，结果是**所有字都一样重**：
 * 标题和副标题、正文和角标挤在一个灰度里，反而没有层级。
 * 1.5 英寸屏上不需要靠粗细去「顶住」AMOLED 的像素扩散 —— 字号和颜色就够了。
 *
 * 现在的规则：
 *
 * | 层级 | 字族 | 例 |
 * |---|---|---|
 * | display / title | `oppo_fonts_medium` | 首页卡片标题、页面标题 |
 * | body / label | `oppo_fonts` | 副标题、说明、角标、时钟 |
 *
 * 关键：`fontWeight` 一律保持 Normal。系统只给了两个真实字面，
 * 声明 SemiBold 会让 Compose 走 Typeface 合成加粗（把笔画横向糊粗），
 * 中文小字号下会明显发脏。
 *
 * 非 ColorOS 设备查不到族名时 `Typeface.create` 静默回退 sans-serif，不会崩。
 */
object OppoFont {

    val regular: FontFamily by lazy { fromSystem("oppo_fonts") }

    /** 中黑。只用于标题类。 */
    val medium: FontFamily by lazy { fromSystem("oppo_fonts_medium") }

    private fun fromSystem(name: String): FontFamily = runCatching {
        FontFamily(Typeface.create(name, Typeface.NORMAL))
    }.getOrElse { FontFamily.Default }

    fun of(weight: FontWeight): FontFamily =
        if (weight.weight >= FontWeight.Medium.weight) medium else regular
}
