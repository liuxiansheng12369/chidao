/*
 * 词岛 · 超级岛歌词 Xposed 模块（小米澎湃 OS / HyperOS）
 * 包名：io.github.liuxiansheng12369.chidao
 * Copyright 2026 liuxiansheng（刘先生）
 * 本文件为 词岛 自研实现。
 *
 * HomeBadges：「模块状态」卡里那几行提示。
 * App 出新版本、歌词源商店里有源能更新，都补在卡里那行原因下面，跟重启提示同一条路径。
 * 点 App 那行进「更多设置」，点源那行进「歌词源商店」。
 */

package com.liuxiansheng.lyricon.app.activity

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Text

/** App 有新版本时用的红。 */
internal val BadgeRed = Color(0xFFE25B5B)
/** 歌词源有新版本时用的琥珀色，跟 App 更新区分开。 */
internal val BadgeAmber = Color(0xFFE8863C)

/**
 * 模块状态卡里的提示行：有哪个就画哪行，都没有就什么都不画。
 * 行样式跟「需重启」那行一致（小字 + 点了才有动作），不抢主文案的位置。
 */
@Composable
internal fun HomeUpdateLines(
    onOpenAdvanced: () -> Unit,
    onOpenLyricSource: () -> Unit,
    fontSize: TextUnit = 12.sp,
    modifier: Modifier = Modifier,
) {
    val appUpdate = com.liuxiansheng.lyricon.app.util.UpdateChecker.result.value
    val sourceCount = com.liuxiansheng.lyricon.app.store.StoreBadge.updates.value
    if (com.liuxiansheng.lyricon.app.BuildConfig.DEBUG) {
        android.util.Log.i(
            "HomeBadges",
            "状态卡提示 App=${appUpdate?.versionName ?: "无"} 源可更新=$sourceCount"
        )
    }
    if (appUpdate == null && sourceCount <= 0) return

    Column(modifier = modifier) {
        appUpdate?.let {
            Text(
                text = "↑ 新版本 ${it.versionName}（点此查看）",
                fontSize = fontSize,
                fontWeight = FontWeight.SemiBold,
                color = BadgeRed,
                modifier = Modifier
                    .offset(x = (-2.5f).dp)
                    .padding(top = 4.dp)
                    .clickable { onOpenAdvanced() },
            )
        }
        if (sourceCount > 0) {
            Text(
                text = "↑ 歌词源 $sourceCount 个可更新（点此进商店）",
                fontSize = fontSize,
                fontWeight = FontWeight.SemiBold,
                color = BadgeAmber,
                modifier = Modifier
                    .offset(x = (-2.5f).dp)
                    .padding(top = 4.dp)
                    .clickable { onOpenLyricSource() },
            )
        }
    }
}
