/*
 * 锁屏与息屏（AOD）歌词 —— 独立设置页
 * 与超级岛设置、状态栏歌词设置平级，首页有独立入口，互不掺和。
 */

package com.liuxiansheng.lyricon.app.activity

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import com.liuxiansheng.lyricon.app.compose.effect.AppBackground
import com.liuxiansheng.lyricon.app.coui.CouiSettingsShell
import com.liuxiansheng.lyricon.app.coui.CouiUiState
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 锁屏/息屏歌词设置页（MainActivity 内部二级页，不新开 Activity：
 * 独立 Activity 会被 SystemUI 当成新窗口，触发大岛重渲染）。
 */
@Composable
fun AodLyricSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    BackHandler(enabled = true) { onBack() }

    SkinTheme {
        val isDark = MiuixTheme.colorScheme.background.luminance() < 0.5f
        SideEffect {
            val window = (context as Activity).window
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            controller.isAppearanceLightStatusBars = !isDark
        }
        AppBackground(isDarkTheme = isDark) {
            val body: @Composable () -> Unit = {
                if (!CouiUiState.enabled.value) {
                    SectionTitle("锁屏与息屏")
                }
                AodLyricSettingsGroup(context)
            }

            if (CouiUiState.enabled.value) {
                CouiSettingsShell(
                    title = "锁屏与息屏",
                    showTitle = true,
                    content = { body() },
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .windowInsetsPadding(WindowInsets.statusBars)
                        .verticalScroll(rememberScrollState())
                ) {
                    SectionTitle("锁屏与息屏")
                    AodLyricSettingsGroup(context)
                }
            }
        }
    }
}
