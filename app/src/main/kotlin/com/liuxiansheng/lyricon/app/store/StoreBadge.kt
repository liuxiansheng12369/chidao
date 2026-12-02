/*
 * 词岛 · 超级岛歌词 Xposed 模块（小米澎湃 OS / HyperOS）
 * 包名：io.github.liuxiansheng12369.chidao
 * Copyright 2026 liuxiansheng（刘先生）
 * 本文件为 词岛 自研实现。
 *
 * StoreBadge：首页提示用的「有几个已装源能更新」。
 * 异步算完写进 Compose State，首页两种布局都能直接读，不重复做 PackageManager 查询。
 */

package com.liuxiansheng.lyricon.app.store

import androidx.compose.runtime.mutableStateOf

object StoreBadge {
    val updates = mutableStateOf(0)
}
