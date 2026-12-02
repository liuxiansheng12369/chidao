/*
 * 息屏歌词专用自绘控件
 * Copyright 2026 liuxiansheng（刘先生）
 * 随词岛整体以 GPL-3.0 发布。
 *
 * 为什么要自绘：TextView 只能整句一个颜色，做不到"唱到哪填到哪"。
 * 这里按 progress 把已唱部分裁出来画第二遍，就能逐字填充；
 * 渐变模式下已唱段用横向渐变，未唱段留半透明底色。
 */

package com.liuxiansheng.lyricon.hyper.root.mediacard.aod

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.view.View
import kotlin.math.abs

class AodLyricTextView(context: Context) : View(context) {

    /** 要画的整句文本 */
    var lyric: String = ""
        set(value) {
            if (value != field) {
                field = value
                requestLayout()
                invalidate()
            }
        }

    var textSizePx: Float = 60f
        set(value) {
            if (value != field) {
                field = value
                requestLayout()
                invalidate()
            }
        }

    /** 未唱部分的颜色（一般是同色低透明度） */
    var baseColor: Int = 0x66FFFFFF
        set(value) {
            if (value != field) {
                field = value
                invalidate()
            }
        }

    /** 已唱部分的颜色 */
    var fillColor: Int = Color.WHITE
        set(value) {
            if (value != field) {
                field = value
                invalidate()
            }
        }

    /** true = 已唱段走彩虹渐变，忽略 fillColor */
    var useGradient: Boolean = false
        set(value) {
            if (value != field) {
                field = value
                invalidate()
            }
        }

    /** 0 左 / 1 中 / 2 右 */
    var alignMode: Int = 1
        set(value) {
            if (value != field) {
                field = value
                invalidate()
            }
        }

    var bold: Boolean = true

    /** 0..1，已唱比例；1 表示整句都已唱完（非逐字模式常驻 1） */
    var progress: Float = 1f
        set(value) {
            val clamped = value.coerceIn(0f, 1f)
            if (abs(clamped - field) > 0.004f) {
                field = clamped
                invalidate()
            }
        }

    /**
     * 真正的逐字用：已唱到第几个字（带小数，小数部分表示当前字填了多少）。
     * 负数表示没有逐字时间、退回按 [progress] 的平均比例裁切。
     */
    var fillChars: Float = -1f
        set(value) {
            if (value < 0f) {
                if (field >= 0f) {
                    field = -1f
                    invalidate()
                }
                return
            }
            if (abs(value - field) > 0.02f) {
                field = value
                invalidate()
            }
        }

    private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        isSubpixelText = true
    }

    private var shownText = ""

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) {
            1080
        } else {
            MeasureSpec.getSize(widthMeasureSpec)
        }
        paint.textSize = textSizePx
        paint.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        val fm = paint.fontMetrics
        val height = (fm.descent - fm.ascent).toInt() + paddingTop + paddingBottom
        setMeasuredDimension(width, height)
    }

    override fun onDraw(canvas: Canvas) {
        val raw = lyric
        if (raw.isEmpty()) return
        paint.textSize = textSizePx
        paint.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        paint.shader = null

        val avail = (width - paddingLeft - paddingRight).toFloat()
        shownText = ellipsize(raw, avail)

        val textWidth = paint.measureText(shownText)
        val x = when (alignMode) {
            0 -> paddingLeft.toFloat()
            2 -> (width - paddingRight - textWidth).coerceAtLeast(paddingLeft.toFloat())
            else -> ((width - textWidth) / 2f).coerceAtLeast(0f)
        }
        val baseline = paddingTop - paint.fontMetrics.ascent

        paint.color = baseColor
        canvas.drawText(shownText, x, baseline, paint)

        if (progress >= 1f && fillChars < 0f) {
            // 整句已唱完，直接整句上色
            paint.color = if (useGradient) applyGradient(x, textWidth) else fillColor
            canvas.drawText(shownText, x, baseline, paint)
            paint.shader = null
            return
        }
        val clipW = clipWidth(shownText, textWidth)
        if (clipW <= 0f) return
        canvas.save()
        canvas.clipRect(x, 0f, x + clipW, height.toFloat())
        if (useGradient) {
            applyGradient(x, textWidth)
        } else {
            paint.color = fillColor
        }
        canvas.drawText(shownText, x, baseline, paint)
        canvas.restore()
        paint.shader = null
    }

    /** 已唱部分的像素宽度：有真实字时间就按字裁，没有就按整句比例裁 */
    private fun clipWidth(text: String, textWidth: Float): Float {
        if (progress >= 1f) return textWidth
        if (fillChars < 0f) return textWidth * progress
        val full = fillChars.toInt().coerceIn(0, text.length)
        if (full >= text.length) return textWidth
        val frac = (fillChars - full).coerceIn(0f, 1f)
        var w = paint.measureText(text, 0, full)
        if (frac > 0f) w += frac * paint.measureText(text, full, full + 1)
        return w.coerceIn(0f, textWidth)
    }

    private fun applyGradient(x: Float, textWidth: Float): Int {
        paint.shader = LinearGradient(
            x, 0f, x + textWidth, 0f,
            RAINBOW_16,
            null,
            Shader.TileMode.CLAMP
        )
        return Color.WHITE
    }

    /** 超宽就按字符截断加省略号，避免 AOD 上跑马灯（息屏不需要滚动） */
    private fun ellipsize(text: String, avail: Float): String {
        if (paint.measureText(text) <= avail) return text
        var end = text.length
        while (end > 1) {
            val candidate = text.substring(0, end) + "…"
            if (paint.measureText(candidate) <= avail) return candidate
            end--
        }
        return text.take(1)
    }

    companion object {
        /** 与全局歌词彩虹同一套 16 色（LyricStyleHelper.RAINBOW_COLORS），息屏上更亮更细 */
        val RAINBOW_16 = intArrayOf(
            0xFFFF6B6B.toInt(), 0xFFFF8787.toInt(), 0xFFFFA94D.toInt(), 0xFFFFC078.toInt(),
            0xFFFFE066.toInt(), 0xFFFFEC99.toInt(), 0xFFC0EB75.toInt(), 0xFF69DB7C.toInt(),
            0xFF38D9A9.toInt(), 0xFF66D9E8.toInt(), 0xFF74C0FC.toInt(), 0xFF4DABF7.toInt(),
            0xFF9775FA.toInt(), 0xFFB197FC.toInt(), 0xFFDA77F2.toInt(), 0xFFF783AC.toInt(),
        )

        /**
         * 息屏专用提亮版：同样的 16 个色相，各自往白色混 45%。
         * 原色系里亮的红/靛本身亮度低，息屏亮度再一压就比未唱的白还暗，
         * 看上去像"填了但不亮"；混白后每个色都保证够亮，色相仍分得开。
         */
        private val RAINBOW_16_LIGHT = IntArray(RAINBOW_16.size) { i ->
            val c = RAINBOW_16[i]
            val r = (Color.red(c) * 0.55f + 255 * 0.45f).toInt().coerceIn(0, 255)
            val g = (Color.green(c) * 0.55f + 255 * 0.45f).toInt().coerceIn(0, 255)
            val b = (Color.blue(c) * 0.55f + 255 * 0.45f).toInt().coerceIn(0, 255)
            Color.rgb(r, g, b)
        }
    }
}
