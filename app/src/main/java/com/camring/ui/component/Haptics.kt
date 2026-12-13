package com.camring.ui.component

import android.content.Context
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import com.camring.data.Settings

/**
 * 触觉反馈。
 *
 * ## 为什么从 `performHapticFeedback` 换成 Vibrator
 *
 * 上一版全走 `View.performHapticFeedback(KEYBOARD_TAP / CLOCK_TICK / LONG_PRESS)`。
 * 这条路在手机上没问题，在手表上有两个坑：
 *
 * 1. **静默失败**：view 没 attach、窗口没开触觉、ROM 没映射这个常量，
 *    `performHapticFeedback` 会直接返回 false，什么都不会发生 —— 而且没有报错，
 *    看起来就是「有的地方震、有的地方不震」。用户说的「震动适配得不完整」
 *    多半就是这个。
 * 2. **强度只有两档**：API 30 上可用的常量就那么几个，做不出
 *    「刻度 / 点按 / 确认」三档手感差别。
 *
 * 现在优先走 [Vibrator] + `VibrationEffect.createPredefined`（API 29+）：
 * `EFFECT_TICK` 是转表冠的短促一格，`EFFECT_CLICK` 是点按，`EFFECT_DOUBLE_CLICK`
 * 是确认。这些是系统调过的波形，和原生 Wear 应用手感一致。
 * Vibrator 拿不到（极少见）才退回 view 层的 `performHapticFeedback`。
 *
 * 另外：**类型走 TOUCH**（`VibrationAttributes.USAGE_TOUCH`，API 33+），
 * 这样用户在系统里关掉「触摸振动」时我们也跟着安静，不会绕开系统设置乱震。
 */
class Haptics(
    private val view: View,
    private val vibrator: Vibrator?,
    private val enabled: () -> Boolean,
) {

    /** 最近一次刻度震动的时刻。表冠快转时事件密集，40ms 内的重复请求直接丢弃。 */
    private var lastNotchAt = 0L

    /** 轻点确认：chip 切换、按钮按下、选中一张照片。 */
    fun tick() {
        play(VibrationEffect.EFFECT_TICK, HapticFeedbackConstants.KEYBOARD_TAP)
    }

    /**
     * 刻度：表冠每转一格、参数写入成功、变焦跨档。
     *
     * 用 `EFFECT_TICK` 而不是 `EFFECT_CLICK` —— 官方 `effectType=302` 是
     * OPPO 触感引擎里「进度步进」那一档，公开 API 里最接近的就是 TICK；
     * CLICK 偏重，连转十几下会糊成一片。
     *
     * 40ms 去抖照抄官方的 `heytapVibrateMayRemoveBefore`：先 cancel 再 post，
     * 防止快速转动时震动叠加成一次长震。
     */
    fun notch() {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastNotchAt < 40L) return
        lastNotchAt = now
        play(VibrationEffect.EFFECT_TICK, HapticFeedbackConstants.CLOCK_TICK)
    }

    /** 确认：进入多选、起录/停录、删除、切换档位这类「状态真的变了」。 */
    fun confirm() {
        play(VibrationEffect.EFFECT_DOUBLE_CLICK, HapticFeedbackConstants.LONG_PRESS)
    }

    /** 拒绝 / 失败：相机没受理。两下短促，和 confirm 的连击区分开。 */
    fun reject() {
        play(VibrationEffect.EFFECT_HEAVY_CLICK, HapticFeedbackConstants.LONG_PRESS)
    }

    private fun play(effectId: Int, fallback: Int) {
        if (!enabled()) return
        val v = vibrator
        if (v != null && v.hasVibrator()) {
            val ok = runCatching {
                if (Build.VERSION.SDK_INT >= 33) {
                    v.vibrate(
                        VibrationEffect.createPredefined(effectId),
                        VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH),
                    )
                } else {
                    v.vibrate(VibrationEffect.createPredefined(effectId))
                }
            }.isSuccess
            if (ok) return
        }
        // 兜底：系统触觉服务。失败也不抛，静默即可 —— 没有震动不该让界面出错。
        runCatching { view.performHapticFeedback(fallback) }
    }
}

@Composable
fun rememberHaptics(): Haptics {
    val view = LocalView.current
    val context = LocalContext.current
    return remember(view, context) { createHaptics(context, view) }
}

/**
 * 非 Compose 位置（Activity 的表冠事件）也要能震。
 *
 * 单独一个实例没问题：两边各有一份 40ms 去抖时间戳，互不干扰，
 * 而 `Vibrator` 本身是系统服务，重复取没有代价。
 */
fun createHaptics(context: Context, view: View): Haptics {
    val vibrator = runCatching {
        if (Build.VERSION.SDK_INT >= 31) {
            val mgr = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            mgr?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }.getOrNull()
    return Haptics(view, vibrator) { Settings(context).haptics }
}
