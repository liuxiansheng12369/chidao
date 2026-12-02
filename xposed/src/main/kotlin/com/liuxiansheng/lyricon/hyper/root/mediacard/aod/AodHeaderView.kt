/*
 * 息屏歌词顶部信息（歌名 / 歌手）
 * Copyright 2026 liuxiansheng（刘先生）
 * 随词岛整体以 GPL-3.0 发布。
 *
 * 和歌词同一套配色，但整行常驻原色、不做逐字填充：
 * 选彩虹就是整行 16 色横向铺开，选白色就是纯白。
 */

package com.liuxiansheng.lyricon.hyper.root.mediacard.aod

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Shader
import android.widget.TextView

class AodHeaderView(context: Context) : TextView(context) {

    /** 非空则整行走这组渐变色（彩虹），为空用 baseSolidColor */
    var gradientColors: IntArray? = null

    var baseSolidColor: Int = 0xCCFFFFFF.toInt()

    /**
     * 单色模式必须走 setTextColor：TextView 自身的文字色会盖掉 onDraw 里临时设的
     * paint.color，之前"选暖白/冰蓝/跟随封面歌名不变色"就是这么来的。
     */
    fun applyColor(solid: Int, gradient: IntArray?) {
        gradientColors = gradient
        if (gradient != null) {
            invalidate()
            return
        }
        paint.shader = null
        baseSolidColor = solid
        if (currentTextColor != solid) setTextColor(solid)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val colors = gradientColors
        if (colors != null && colors.isNotEmpty()) {
            paint.shader = LinearGradient(
                0f, 0f, width.toFloat().coerceAtLeast(1f), 0f,
                colors, null, Shader.TileMode.CLAMP
            )
        } else {
            paint.shader = null
            paint.color = baseSolidColor
        }
        super.onDraw(canvas)
    }
}
