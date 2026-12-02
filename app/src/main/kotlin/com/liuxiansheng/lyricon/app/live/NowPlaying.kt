/*
 * 词岛 · 超级岛歌词 Xposed 模块（小米澎湃 OS / HyperOS）
 * 包名：io.github.liuxiansheng12369.chidao
 * Copyright 2026 liuxiansheng（刘先生）
 * 本文件为 词岛 自研实现。
 */

package com.liuxiansheng.lyricon.app.live

import android.content.Context

/** 一帧"正在播放"实时状态（由 SystemUI 侧推送）。 */
data class NowPlaying(
    val title: String = "",
    val artist: String = "",
    val playing: Boolean = false,
    val packageName: String = "",
    val lyric: String = "",
    val next: String = "",
    val durationMs: Long = 0L,
    val positionMs: Long = 0L,
    val updatedAt: Long = 0L,
    /** 当前注册上来的歌词 provider 包名（歌词源页自检用）。 */
    val providerPackage: String = "",
    /** 当前 provider 对应的播放器包名。 */
    val providerPlayerPackage: String = "",
    /** provider 最近一次变化的时间戳。 */
    val providerUpdatedAt: Long = 0L,
    /** 当前封面图的持有标签（"歌名|歌手"；与这张图对不上就说明图是上一首的）。 */
    val coverTag: String = "",
) {
    val hasTrack: Boolean get() = title.isNotBlank() && title != LiveStateProvider.NOT_PLAYING
}

object NowPlayingReader {
    fun read(context: Context): NowPlaying {
        val p = LiveStateProvider.livePrefs(context)
        val playing = p.getBoolean(LiveStateProvider.KEY_PLAYING, false)
        val rawPos = p.getLong(LiveStateProvider.KEY_POSITION_MS, 0L)
        // SystemUI 那一侧是每 500ms 才推一帧（位置按 500ms 分桶），直接拿去打轴
        // 只能落到半秒格子上。这里按「距离这一帧送达过了多久」往前补，把台阶抹平。
        val at = p.getLong(LiveStateProvider.KEY_UPDATED_AT, 0L)
        val pos = if (playing && at > 0L) {
            val dt = (System.currentTimeMillis() - at).coerceIn(0L, 2_000L)
            rawPos + dt
        } else {
            rawPos
        }
        return NowPlaying(
            title = p.getString(LiveStateProvider.KEY_TITLE, "").orEmpty(),
            artist = p.getString(LiveStateProvider.KEY_ARTIST, "").orEmpty(),
            playing = playing,
            packageName = p.getString(LiveStateProvider.KEY_PKG, "").orEmpty(),
            lyric = p.getString(LiveStateProvider.KEY_LYRIC, "").orEmpty(),
            next = p.getString(LiveStateProvider.KEY_NEXT, "").orEmpty(),
            durationMs = p.getLong(LiveStateProvider.KEY_DURATION_MS, 0L),
            positionMs = pos,
            updatedAt = p.getLong(LiveStateProvider.KEY_UPDATED_AT, 0L),
            providerPackage = p.getString(LiveStateProvider.KEY_PROVIDER_PKG, "").orEmpty(),
            providerPlayerPackage = p.getString(LiveStateProvider.KEY_PROVIDER_PLAYER, "").orEmpty(),
            providerUpdatedAt = p.getLong(LiveStateProvider.KEY_PROVIDER_AT, 0L),
            coverTag = p.getString(LiveStateProvider.KEY_COVER_TAG, "").orEmpty(),
        )
    }

    /** 当前这首歌的封面文件（标签对不上、或文件还没落盘就返回 null）。 */
    fun coverFile(context: Context, state: NowPlaying): java.io.File? {
        val tag = state.coverTag
        if (tag.isBlank()) return null
        val expected = "${state.title}|${state.artist}"
        if (tag != expected) return null
        val file = java.io.File(context.filesDir, LiveStateProvider.COVER_FILE)
        return file.takeIf { it.isFile && it.length() > 0L }
    }

    /** 预览里显示的主行：有歌词显示歌词，没有就退回歌名。 */
    fun mainLine(state: NowPlaying): String = when {
        state.lyric.isNotBlank() -> state.lyric
        state.hasTrack -> state.title
        else -> LiveStateProvider.NOT_PLAYING
    }

    /** 预览里的副行：下一句歌词 / 歌名-歌手。 */
    fun subLine(state: NowPlaying): String = when {
        state.next.isNotBlank() -> state.next
        state.hasTrack && state.artist.isNotBlank() -> "${state.title} · ${state.artist}"
        state.hasTrack -> state.title
        else -> "打开音乐 App 播放即可实时显示"
    }
}
