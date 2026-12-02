/*
 * 词岛 · YoYo 换句动画预设表（原样照搬上游 lyric:view 的 yoyo 包）
 * 包名：io.github.liuxiansheng12369.chidao
 * Copyright 2026 liuxiansheng（刘先生）
 *
 * 条目、顺序、名称全部照抄上游：
 *   Lyricon-kifranei/res/values/anim_names.xml（名称，含全角「＆」）
 *   Lyricon-kifranei/app/.../pkg/page/YoYoTranslates.kt（id ↔ 名称映射）
 * 上游共 26 条（含「默认」），其中 default 与 fade_out_left_fade_in_right 是同一实现，
 * 上游设置页不单独列「默认」，所以这里也是 25 条，顺序与上游完全一致，不做任何合并。
 * 编号 100..124 与展示顺序一一对应，选哪条播哪条。
 *
 * 词岛的换句是"双行布局"：换行瞬间新句已经在主行，只播预设的「入场」那一半。
 */

package com.liuxiansheng.lyricon.lyric.render.yoyo

internal object YoYoPresetCatalog {

    /** 设置项里的编号起点：100 以上都是 YoYo 预设 */
    const val BASE = 100

    data class Entry(val value: Int, val id: String, val label: String)

    private val entries: List<Entry> = listOf(
        Entry(100, "fade_out_fade_in", "渐隐渐现"),
        Entry(101, "fade_out_up_fade_in_up", "向上渐隐＆向上渐现"),
        Entry(102, "fade_out_down_fade_in_down", "向下渐隐＆向下渐现"),
        Entry(103, "fade_out_left_fade_in_right", "向左渐隐＆右侧渐现"),
        Entry(104, "fade_out_left_fade_in_up", "向左渐隐＆向上渐现"),
        Entry(105, "fade_out_left_zoom_in", "向左渐隐＆缩放渐现"),
        Entry(106, "fade_out_left_landing", "向左渐隐＆柔缓着陆"),
        Entry(107, "fade_out_right_fade_in_left", "向右渐隐＆左侧渐现"),
        Entry(108, "fade_out_right_fade_in_up", "向右渐隐＆向上渐现"),
        Entry(109, "fade_out_right_zoom_in", "向右渐隐＆缩放渐现"),
        Entry(110, "fade_out_right_landing", "向右渐隐＆聚焦着陆"),
        Entry(111, "slide_out_left_slide_in_right", "左侧滑出＆右侧滑入"),
        Entry(112, "slide_out_left_fade_in_up", "左侧滑出＆向上渐现"),
        Entry(113, "slide_out_left_zoom_in", "左侧滑出＆缩放渐现"),
        Entry(114, "slide_out_left_landing", "左侧滑出＆柔缓着陆"),
        Entry(115, "slide_out_right_slide_in_left", "右侧滑出＆左侧滑入"),
        Entry(116, "slide_out_right_fade_in_up", "右侧滑出＆向上渐现"),
        Entry(117, "slide_out_right_zoom_in", "右侧滑出＆缩放渐现"),
        Entry(118, "slide_out_right_landing", "右侧滑出＆柔缓着陆"),
        Entry(119, "flip_out_x_flip_in_x", "X轴翻转"),
        Entry(120, "flip_out_y_flip_in_y", "Y轴翻转"),
        Entry(121, "rotate_out_rotate_in", "旋转"),
        Entry(122, "zoom_out_zoom_in", "缩放"),
        Entry(123, "fade_out_left_zoom_in_right", "向左渐隐＆右侧缩放渐现"),
        Entry(124, "fade_out_right_zoom_in_left", "向右渐隐＆左侧缩放渐现")
    )

    fun all(): List<Entry> = entries

    fun idForValue(value: Int): String? =
        entries.firstOrNull { it.value == value }?.id

    fun labelForValue(value: Int): String? =
        entries.firstOrNull { it.value == value }?.label
}
