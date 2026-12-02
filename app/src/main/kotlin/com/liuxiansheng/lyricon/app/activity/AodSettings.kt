/*
 * 锁屏与息屏（AOD）设置 —— 独立分组
 * 与超级岛、状态栏歌词互不掺和：本页只放息屏/锁屏相关的开关与样式。
 */

package com.liuxiansheng.lyricon.app.activity

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.liuxiansheng.lyricon.app.util.MasterPrefs
import com.liuxiansheng.lyricon.axis.ui.Font
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** AOD 歌词相关设置键（SystemUI 侧同名读取） */
object AodPrefs {
    const val KEY_ENABLED = "key_hook_enable_aod_lyric"
    const val KEY_LINE_COUNT = "key_aod_line_count"
    const val KEY_ALIGN = "key_aod_align"
    const val KEY_SIZE = "key_aod_size"
    const val KEY_POSITION = "key_aod_position"
    const val KEY_SHOW_NEXT = "key_aod_show_next"
    const val KEY_KEEP_ALIVE = "key_aod_keep_alive"
    const val KEY_COLOR_MODE = "key_aod_color_mode"
    const val KEY_KARAOKE = "key_aod_karaoke"
    const val KEY_HEADER = "key_aod_header"
}

private fun sysProp(key: String): String = runCatching {
    val cls = Class.forName("android.os.SystemProperties")
    cls.getMethod("get", String::class.java).invoke(null, key) as? String ?: ""
}.getOrDefault("")

/**
 * 息屏歌词是挂在系统界面的 AodView 上自绘的，只有小米系的 SystemUI 有这个容器。
 * 其它系统（ColorOS / OriginOS / 原生 Android 等）打开也没有挂载点，直接给出提示。
 */
private fun isMiuiLikeRom(): Boolean =
    sysProp("ro.mi.os.version.name").isNotBlank() || sysProp("ro.miui.ui.version.name").isNotBlank()

/** 非小米系系统时显示的不支持提示 */
@Composable
private fun AodUnsupportedHint() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Text("当前系统可能不支持", fontSize = Font.body, color = MiuixTheme.colorScheme.onSurface)
        Spacer(Modifier.height(4.dp))
        Text(
            "息屏歌词要在系统界面里自绘，只有小米 MIUI / HyperOS 的 SystemUI 才有 AodView 容器。" +
                "其它系统打开后不会显示，也不会影响系统原有息屏画面。",
            fontSize = Font.label,
            color = Color.Gray
        )
    }
}

@Composable
fun AodLyricSettingsGroup(context: Context) {
    val supported = remember { isMiuiLikeRom() }
    SectionCard {
        if (!supported) AodUnsupportedHint()

        PrefSwitch(
            context = context,
            key = AodPrefs.KEY_ENABLED,
            default = false,
            title = "息屏歌词",
            summary = "AOD（息屏显示）面板上显示当前歌词，只在系统界面里绘制"
        )

        var colorMode by remember {
            mutableIntStateOf(MasterPrefs.getInt(context, AodPrefs.KEY_COLOR_MODE, 0).coerceIn(0, 4))
        }
        PrefChoiceRow(
            title = "配色",
            summary = "跟随封面会自动取封面主色，暗封面上会抬亮保证看得清",
            options = listOf("纯白", "暖白", "冰蓝", "彩虹渐变", "跟随封面"),
            selectedIndex = colorMode,
            onSelectedIndexChange = { i ->
                colorMode = i
                MasterPrefs.setInt(context, AodPrefs.KEY_COLOR_MODE, i)
            },
        )

        PrefSwitch(
            context = context,
            key = AodPrefs.KEY_KARAOKE,
            default = false,
            title = "逐字填充",
            summary = "唱到哪填到哪：已唱部分实色，未唱部分半透明（默认关，会持续出帧、略耗电）"
        )

        var header by remember {
            mutableIntStateOf(MasterPrefs.getInt(context, AodPrefs.KEY_HEADER, 1).coerceIn(0, 3))
        }
        PrefChoiceRow(
            title = "顶部信息",
            summary = "在歌词上方显示正在播放的歌名 / 歌手",
            options = listOf("不显示", "歌名+歌手", "只歌名", "只歌手"),
            selectedIndex = header,
            onSelectedIndexChange = { i ->
                header = i
                MasterPrefs.setInt(context, AodPrefs.KEY_HEADER, i)
            },
        )

        var lineCount by remember {
            mutableIntStateOf(
                MasterPrefs.getInt(context, AodPrefs.KEY_LINE_COUNT, 2).coerceIn(1, 2)
            )
        }
        PrefChoiceRow(
            title = "显示行数",
            summary = "只显示当前句，或当前句 + 下一句",
            options = listOf("1 行", "2 行"),
            selectedIndex = lineCount - 1,
            onSelectedIndexChange = { i ->
                lineCount = i + 1
                MasterPrefs.setInt(context, AodPrefs.KEY_LINE_COUNT, lineCount)
            },
        )

        var align by remember {
            mutableIntStateOf(MasterPrefs.getInt(context, AodPrefs.KEY_ALIGN, 1).coerceIn(0, 2))
        }
        PrefChoiceRow(
            title = "对齐方式",
            summary = "歌词在屏幕上的水平位置",
            options = listOf("左对齐", "居中", "右对齐"),
            selectedIndex = align,
            onSelectedIndexChange = { i ->
                align = i
                MasterPrefs.setInt(context, AodPrefs.KEY_ALIGN, i)
            },
        )

        var size by remember {
            mutableIntStateOf(MasterPrefs.getInt(context, AodPrefs.KEY_SIZE, 1).coerceIn(0, 3))
        }
        PrefChoiceRow(
            title = "字号",
            summary = "当前句文字大小",
            options = listOf("小", "标准", "大", "超大"),
            selectedIndex = size,
            onSelectedIndexChange = { i ->
                size = i
                MasterPrefs.setInt(context, AodPrefs.KEY_SIZE, i)
            },
        )

        var position by remember {
            mutableIntStateOf(MasterPrefs.getInt(context, AodPrefs.KEY_POSITION, 2).coerceIn(0, 2))
        }
        PrefChoiceRow(
            title = "垂直位置",
            summary = "偏上会靠近时钟，偏下会靠近底部",
            options = listOf("偏上", "居中", "偏下"),
            selectedIndex = position,
            onSelectedIndexChange = { i ->
                position = i
                MasterPrefs.setInt(context, AodPrefs.KEY_POSITION, i)
            },
        )

        PrefSwitch(
            context = context,
            key = AodPrefs.KEY_SHOW_NEXT,
            default = true,
            title = "显示下一句",
            summary = "在当前句下面用较小字号预告下一句"
        )

        PrefSwitch(
            context = context,
            key = AodPrefs.KEY_KEEP_ALIVE,
            default = true,
            title = "息屏保持亮起",
            summary = "歌词显示期间让 AOD 不被系统提前收起，耗电会略增"
        )
    }
}
