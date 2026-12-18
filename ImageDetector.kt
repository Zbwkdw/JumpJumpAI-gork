package com.jumpjump.ai

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 跳一跳画面识别：
 * 1. 找棋子（小跳人）底部中心
 * 2. 找下一个平台的中心
 *
 * 不依赖 OpenCV，纯像素扫描，兼容性更好。
 * 棋子特征：身体偏暗、顶部有彩色帽子；底部有较明显的基座色。
 */
class ImageDetector {

    fun detect(bitmap: Bitmap): JumpTarget? {
        if (bitmap.width < 200 || bitmap.height < 200) return null

        val player = findPlayer(bitmap) ?: return null
        val platform = findPlatform(bitmap, player) ?: return null
        val distance = hypot(platform.x - player.x, platform.y - player.y)
        if (distance < 30f) return null

        return JumpTarget(player, platform, distance)
    }

    /**
     * 在画面中部偏下区域扫描棋子。
     * 微信跳一跳棋子身体 RGB 大致：R 偏高、G/B 偏低（偏橙/褐），
     * 底部有更深色阴影。这里用多条件投票找「最可能的棋子底部」。
     */
    private fun findPlayer(bitmap: Bitmap): Point2D? {
        val w = bitmap.width
        val h = bitmap.height

        // 棋子通常在屏幕中下部 25%~75% 高度、中间 20%~80% 宽度
        val x0 = (w * 0.15f).toInt()
        val x1 = (w * 0.85f).toInt()
        val y0 = (h * 0.30f).toInt()
        val y1 = (h * 0.75f).toInt()

        var bestX = -1
        var bestY = -1
        var bestScore = 0

        // 自下而上扫描，优先找棋子脚底
        var y = y1
        while (y >= y0) {
            var x = x0
            while (x < x1) {
                val score = playerPixelScore(bitmap, x, y)
                if (score > bestScore) {
                    // 确认上方有一段「身体」
                    val bodyOk = hasPlayerBodyAbove(bitmap, x, y)
                    if (bodyOk) {
                        bestScore = score
                        bestX = x
                        bestY = y
                    }
                }
                x += 2
            }
            y -= 2
        }

        if (bestScore < 3 || bestX < 0) return null

        // 微调到棋子底部中心：在附近横向找同类像素中心
        val centerX = refinePlayerX(bitmap, bestX, bestY)
        return Point2D(centerX.toFloat(), bestY.toFloat())
    }

    private fun playerPixelScore(bitmap: Bitmap, x: Int, y: Int): Int {
        if (x < 1 || y < 1 || x >= bitmap.width - 1 || y >= bitmap.height - 1) return 0
        val c = bitmap.getPixel(x, y)
        val r = Color.red(c)
        val g = Color.green(c)
        val b = Color.blue(c)

        var score = 0
        // 棋子主体：偏暗暖色 / 紫褐
        if (r in 40..180 && g in 20..140 && b in 20..140) {
            if (r > g && r > b) score += 2          // 偏红褐
            if (abs(r - g) < 40 && abs(g - b) < 40 && r < 120) score += 2 // 偏灰暗
            if (r > 80 && g < 90 && b < 100) score += 1
        }
        // 棋子顶部常有更亮/彩色区域，脚底阴影更深
        val below = if (y + 3 < bitmap.height) brightness(bitmap.getPixel(x, y + 3)) else 255
        val above = if (y - 8 >= 0) brightness(bitmap.getPixel(x, y - 8)) else 0
        if (below > brightness(c) + 15) score += 1 // 下方更亮（落在平台上）
        if (above < brightness(c) + 30) score += 1

        return score
    }

    private fun hasPlayerBodyAbove(bitmap: Bitmap, x: Int, y: Int): Boolean {
        var hits = 0
        for (dy in 4..40 step 4) {
            val yy = y - dy
            if (yy < 0) break
            val c = bitmap.getPixel(x.coerceIn(0, bitmap.width - 1), yy)
            val r = Color.red(c)
            val g = Color.green(c)
            val b = Color.blue(c)
            if (r in 30..200 && g in 20..160 && b in 20..160 && max(r, max(g, b)) - min(r, min(g, b)) < 90) {
                hits++
            }
        }
        return hits >= 3
    }

    private fun refinePlayerX(bitmap: Bitmap, x: Int, y: Int): Int {
        var left = x
        var right = x
        val limit = 40
        while (left > x - limit && left > 0) {
            if (playerPixelScore(bitmap, left - 1, y) < 2) break
            left--
        }
        while (right < x + limit && right < bitmap.width - 1) {
            if (playerPixelScore(bitmap, right + 1, y) < 2) break
            right++
        }
        return (left + right) / 2
    }

    /**
     * 找下一个平台中心。
     * 策略：从棋子位置向左右两侧上方扫描，找与背景色差大的「台面」区域，
     * 取离棋子更远且面积合理的一块的中心。
     */
    private fun findPlatform(bitmap: Bitmap, player: Point2D): Point2D? {
        val w = bitmap.width
        val h = bitmap.height
        val px = player.x.toInt()
        val py = player.y.toInt()

        // 采样背景色（屏幕上方）
        val bg = sampleBackground(bitmap)

        // 在棋子上方、左右两侧找与背景差异大的色块
        val candidates = mutableListOf<Point2D>()

        val yTop = (h * 0.20f).toInt()
        val yBot = (py - 20).coerceAtLeast(yTop + 10)

        // 向右扫描
        scanSide(bitmap, px + 30, w - 10, yTop, yBot, bg, candidates)
        // 向左扫描
        scanSide(bitmap, 10, px - 30, yTop, yBot, bg, candidates)

        if (candidates.isEmpty()) {
            // 回退：找棋子右上方亮度突变的水平线中点
            return fallbackPlatform(bitmap, player, bg)
        }

        // 选距离棋子适中、且较「靠上」的候选（下一平台通常在斜上方）
        return candidates.maxByOrNull { c ->
            val dist = hypot(c.x - player.x, c.y - player.y)
            // 偏好中等距离 + 略靠上
            dist * 0.7f + (player.y - c.y) * 0.3f
        }
    }

    private fun scanSide(
        bitmap: Bitmap,
        xStart: Int,
        xEnd: Int,
        yTop: Int,
        yBot: Int,
        bg: IntArray,
        out: MutableList<Point2D>
    ) {
        val stepX = if (xEnd >= xStart) 4 else -4
        var x = xStart
        while ((stepX > 0 && x < xEnd) || (stepX < 0 && x > xEnd)) {
            // 自上而下找第一个非背景像素（平台顶边）
            var topY = -1
            var botY = -1
            var y = yTop
            while (y < yBot) {
                val c = bitmap.getPixel(x.coerceIn(0, bitmap.width - 1), y)
                if (colorDistance(c, bg) > 45) {
                    if (topY < 0) topY = y
                    botY = y
                } else if (topY >= 0 && botY - topY > 8) {
                    break
                }
                y += 3
            }
            if (topY >= 0 && botY > topY + 6) {
                // 横向扩展找平台宽度中心
                val midY = (topY + min(botY, topY + 30)) / 2
                val cx = expandPlatformCenterX(bitmap, x, midY, bg)
                out.add(Point2D(cx.toFloat(), topY.toFloat() + 8f))
            }
            x += stepX
        }
    }

    private fun expandPlatformCenterX(bitmap: Bitmap, x: Int, y: Int, bg: IntArray): Int {
        var left = x
        var right = x
        val limit = 120
        while (left > x - limit && left > 1) {
            val c = bitmap.getPixel(left - 1, y.coerceIn(0, bitmap.height - 1))
            if (colorDistance(c, bg) < 40) break
            left--
        }
        while (right < x + limit && right < bitmap.width - 2) {
            val c = bitmap.getPixel(right + 1, y.coerceIn(0, bitmap.height - 1))
            if (colorDistance(c, bg) < 40) break
            right++
        }
        return (left + right) / 2
    }

    private fun fallbackPlatform(bitmap: Bitmap, player: Point2D, bg: IntArray): Point2D? {
        val w = bitmap.width
        val h = bitmap.height
        val px = player.x.toInt()
        val py = player.y.toInt()

        // 简单：在右上方找最大连续非背景行的中点
        var best: Point2D? = null
        var bestLen = 0
        for (y in (h * 0.25f).toInt() until (py - 30).coerceAtLeast((h * 0.25f).toInt()) step 4) {
            var runStart = -1
            var x = (px + 20).coerceAtMost(w - 1)
            while (x < w - 5) {
                val c = bitmap.getPixel(x, y)
                if (colorDistance(c, bg) > 50) {
                    if (runStart < 0) runStart = x
                } else {
                    if (runStart >= 0) {
                        val len = x - runStart
                        if (len > bestLen && len in 20..300) {
                            bestLen = len
                            best = Point2D((runStart + x) / 2f, y.toFloat())
                        }
                        runStart = -1
                    }
                }
                x += 3
            }
        }
        return best
    }

    private fun sampleBackground(bitmap: Bitmap): IntArray {
        // 取顶部中央几块区域平均色作为背景
        val w = bitmap.width
        val samples = intArrayOf(0, 0, 0)
        var count = 0
        for (y in 10 until 80 step 8) {
            for (x in w / 4 until w * 3 / 4 step 12) {
                val c = bitmap.getPixel(x, y)
                samples[0] += Color.red(c)
                samples[1] += Color.green(c)
                samples[2] += Color.blue(c)
                count++
            }
        }
        if (count == 0) return intArrayOf(240, 240, 240)
        return intArrayOf(samples[0] / count, samples[1] / count, samples[2] / count)
    }

    private fun colorDistance(pixel: Int, bg: IntArray): Int {
        val dr = Color.red(pixel) - bg[0]
        val dg = Color.green(pixel) - bg[1]
        val db = Color.blue(pixel) - bg[2]
        return abs(dr) + abs(dg) + abs(db)
    }

    private fun brightness(c: Int): Int {
        return (Color.red(c) + Color.green(c) + Color.blue(c)) / 3
    }

    private fun hypot(a: Float, b: Float): Float = sqrt(a * a + b * b)
}
