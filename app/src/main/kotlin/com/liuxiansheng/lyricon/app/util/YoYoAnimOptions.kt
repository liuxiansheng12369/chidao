package com.liuxiansheng.lyricon.app.util

/**
 * YoYo 换句动画预设（原样照搬上游 yoyo 包），编号 100..124。
 * 条目、顺序、名称与上游 anim_names.xml 完全一致（25 条，不做任何合并），
 * 且必须与 xposed 侧 `YoYoPresetCatalog` 逐条对齐。
 */
object YoYoAnimOptions {

    private val entries = listOf(
        100 to "渐隐渐现",
        101 to "向上渐隐＆向上渐现",
        102 to "向下渐隐＆向下渐现",
        103 to "向左渐隐＆右侧渐现",
        104 to "向左渐隐＆向上渐现",
        105 to "向左渐隐＆缩放渐现",
        106 to "向左渐隐＆柔缓着陆",
        107 to "向右渐隐＆左侧渐现",
        108 to "向右渐隐＆向上渐现",
        109 to "向右渐隐＆缩放渐现",
        110 to "向右渐隐＆聚焦着陆",
        111 to "左侧滑出＆右侧滑入",
        112 to "左侧滑出＆向上渐现",
        113 to "左侧滑出＆缩放渐现",
        114 to "左侧滑出＆柔缓着陆",
        115 to "右侧滑出＆左侧滑入",
        116 to "右侧滑出＆向上渐现",
        117 to "右侧滑出＆缩放渐现",
        118 to "右侧滑出＆柔缓着陆",
        119 to "X轴翻转",
        120 to "Y轴翻转",
        121 to "旋转",
        122 to "缩放",
        123 to "向左渐隐＆右侧缩放渐现",
        124 to "向右渐隐＆左侧缩放渐现",
    )

    val options: List<Pair<String, String>> = entries.map { (_, label) -> label to "" }

    val values: List<Int> = entries.map { (value, _) -> value }
}
