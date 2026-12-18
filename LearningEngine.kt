package com.jumpjump.ai

import android.content.Context
import android.content.SharedPreferences
import kotlin.math.abs

/**
 * 自适应按压系数学习器。
 *
 * 原理：pressTime ≈ distance * factor
 * 根据落地结果微调 factor：
 * - 跳过了（落点偏远）→ 减小 factor
 * - 跳不到（落点偏近）→ 增大 factor
 * - 成功落在平台上 → 小幅收敛到当前实际系数
 */
class LearningEngine(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("jump_learning", Context.MODE_PRIVATE)

    private var factor: Float = prefs.getFloat(KEY_FACTOR, DEFAULT_FACTOR)
    private val learningRate: Float = 0.04f

    fun getFactor(): Float = factor

    fun setFactor(value: Float) {
        factor = value.coerceIn(MIN_FACTOR, MAX_FACTOR)
        persist()
    }

    /**
     * @param distance 像素距离
     * @param pressTime 实际按压时长 ms
     * @param outcome 落地结果：TOO_FAR / TOO_NEAR / GOOD / UNKNOWN
     */
    fun update(distance: Float, pressTime: Long, outcome: Outcome) {
        if (distance <= 10f || pressTime <= 0L) return

        val actual = pressTime.toFloat() / distance
        when (outcome) {
            Outcome.TOO_FAR -> {
                // 跳过了，系数偏大
                factor -= learningRate * maxOf(0.1f, abs(actual - factor) + 0.15f)
            }
            Outcome.TOO_NEAR -> {
                // 跳不到，系数偏小
                factor += learningRate * maxOf(0.1f, abs(actual - factor) + 0.15f)
            }
            Outcome.GOOD -> {
                // 成功：向实际系数轻微靠拢
                factor = factor * 0.85f + actual * 0.15f
            }
            Outcome.UNKNOWN -> {
                // 无法判断，不做大调整
            }
        }
        factor = factor.coerceIn(MIN_FACTOR, MAX_FACTOR)
        persist()
    }

    fun calculatePressTime(distance: Float): Long {
        return (distance * factor)
            .toLong()
            .coerceIn(MIN_PRESS_MS, MAX_PRESS_MS)
    }

    private fun persist() {
        prefs.edit().putFloat(KEY_FACTOR, factor).apply()
    }

    enum class Outcome {
        TOO_FAR, TOO_NEAR, GOOD, UNKNOWN
    }

    companion object {
        private const val KEY_FACTOR = "press_factor"
        const val DEFAULT_FACTOR = 1.35f
        private const val MIN_FACTOR = 0.5f
        private const val MAX_FACTOR = 2.8f
        private const val MIN_PRESS_MS = 80L
        private const val MAX_PRESS_MS = 2800L
    }
}
