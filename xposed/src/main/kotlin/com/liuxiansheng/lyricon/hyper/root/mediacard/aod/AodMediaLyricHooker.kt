/*
 * 息屏歌词 —— SystemUI 息屏根容器（AodView）内自绘
 * Copyright 2026 liuxiansheng（刘先生）
 * 随词岛整体以 GPL-3.0 发布。
 *
 * 真机取证（OS4.0.9.0，aod_show_style=2）：
 *  - com.miui.aod 进程根本不存在，AOD 画面由 SystemUI 画；
 *  - 根容器是 com.android.keyguard.widget.AodView（id=aod_root_view，1200x2608 全屏），
 *    由 com.android.keyguard.injector.DozeServiceHostInjector 持有，运行时 setVisibility(VISIBLE)。
 * 所以挂载点选它，歌词显示内容与样式完全由词岛控制。
 *
 * 只挂 View 不够：doze 下不持 draw wake lock 就不提交新帧，必须
 *  1) newWakeLock(0x80) 并在内容变化时 acquire(1s)；
 *  2) 借 DozeServiceHost 的 dozeTimeTick（DozeUi$$ExternalSyntheticLambda0）请求重绘。
 * 这两步照抄上游 HyperLyrics-Enhanced 的实现。
 */

package com.liuxiansheng.lyricon.hyper.root.mediacard.aod

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import com.liuxiansheng.lyricon.hyper.root.LyriconDataBridge
import com.liuxiansheng.lyricon.hyper.root.utils.HookLogger
import io.github.libxposed.api.XposedInterface.Chain
import io.github.libxposed.api.XposedInterface.Hooker
import io.github.libxposed.api.XposedModule
import java.lang.ref.WeakReference
import java.lang.reflect.Field

object AodMediaLyricHooker {

    private const val TAG = "AodLyric"

    private const val AOD_VIEW_CLASS = "com.android.keyguard.widget.AodView"
    private const val DOZE_HOST_CLASS = "com.android.systemui.statusbar.phone.DozeServiceHost"
    private const val DOZE_TICK_CLASS = "com.android.systemui.doze.DozeUi\$\$ExternalSyntheticLambda0"

    private const val KEY_AOD_LYRIC = "key_hook_enable_aod_lyric"

    private const val DRAW_WAKE_LOCK_LEVEL = 0x80
    private const val DRAW_WAKE_LOCK_TIMEOUT_MS = 1_000L

    private const val POLL_WITH_LYRIC_MS = 200L
    private const val POLL_NO_LYRIC_MS = 500L

    /** 歌词层距面板底部比例 */
    private const val BOTTOM_RATIO = 0.18f

    private const val TAG_LINE = "lyricon_aod_line"
    private const val TAG_NEXT = "lyricon_aod_next"

    private var module: XposedModule? = null
    private var prefs: SharedPreferences? = null

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    private var overlayRef: WeakReference<FrameLayout>? = null
    private var hostRef: WeakReference<ViewGroup>? = null
    private var wakeLock: PowerManager.WakeLock? = null

    @Volatile
    private var aodShown = false

    @Volatile
    private var pollScheduled = false

    private var running = false
    private var lastText: String? = null
    private var lastFrameTickAt = 0L

    @Volatile
    private var dozeHost: WeakReference<Any?> = WeakReference(null)
    private var dozeHooked = false

    private val ticker = object : Runnable {
        override fun run() {
            pollScheduled = false
            if (!running) return
            runCatching { tick() }.onFailure { HookLogger.e(TAG, "息屏歌词刷新异常", it) }
            if (aodShown) scheduleNext()
        }
    }

    private fun scheduleNext() {
        if (pollScheduled) return
        pollScheduled = true
        mainHandler.postDelayed(
            ticker,
            if (currentText().isEmpty()) POLL_NO_LYRIC_MS else POLL_WITH_LYRIC_MS
        )
    }

    fun hook(
        xposedModule: XposedModule,
        classLoader: ClassLoader,
        context: Context,
        remotePrefs: SharedPreferences?
    ) {
        module = xposedModule
        prefs = remotePrefs
        if (running) return

        val clazz = runCatching { classLoader.loadClass(AOD_VIEW_CLASS) }.getOrNull()
        if (clazz == null) {
            HookLogger.w(TAG, "未找到 $AOD_VIEW_CLASS，息屏歌词不可用")
            return
        }
        val method = runCatching {
            clazz.getDeclaredMethod("setVisibility", Int::class.javaPrimitiveType)
        }.getOrNull()
        if (method == null) {
            HookLogger.w(TAG, "$AOD_VIEW_CLASS 没有 setVisibility(I)V")
            return
        }
        runCatching {
            xposedModule.deoptimize(method)
            xposedModule.hook(method).intercept(VisibilityHook())
            running = true
            HookLogger.i(TAG, "息屏歌词已挂 $AOD_VIEW_CLASS.setVisibility（SystemUI 自绘）")
        }.onFailure { HookLogger.e(TAG, "息屏歌词 hook 安装失败", it) }
    }

    /** 捕获 DozeServiceHost，用于请求 AOD 原生帧刷新（用 SystemUI 主 classloader） */
    fun hookDozeHost(xposedModule: XposedModule, classLoader: ClassLoader) {
        if (dozeHooked) return
        val hostClass = runCatching { classLoader.loadClass(DOZE_HOST_CLASS) }.getOrNull()
        if (hostClass == null) {
            HookLogger.w(TAG, "未找到 $DOZE_HOST_CLASS，AOD 帧刷新不可用")
            return
        }
        var count = 0
        hostClass.declaredConstructors.forEach { constructor ->
            runCatching {
                constructor.isAccessible = true
                xposedModule.deoptimize(constructor)
                xposedModule.hook(constructor).intercept(HostCtorHook())
                count++
            }.onFailure { HookLogger.w(TAG, "DozeServiceHost 构造器 hook 失败：${it.message}") }
        }
        if (count > 0) {
            dozeHooked = true
            HookLogger.i(TAG, "DozeServiceHost 已挂钩：constructors=$count")
        }
    }

    private class HostCtorHook : Hooker {
        override fun intercept(chain: Chain): Any? {
            val result = chain.proceed()
            chain.thisObject?.let {
                dozeHost = WeakReference(it)
                HookLogger.i(TAG, "已捕获 DozeServiceHost，AOD 原生帧刷新可用")
            }
            return result
        }
    }

    private fun requestAodFrameRefresh() {
        val host = dozeHost.get() ?: return
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastFrameTickAt < 150L) return
        lastFrameTickAt = now
        val cl = host.javaClass.classLoader ?: return
        val tickClass = runCatching { cl.loadClass(DOZE_TICK_CLASS) }.getOrNull() ?: return
        runCatching {
            createTickRunnable(tickClass, host).run()
        }.onFailure { HookLogger.w(TAG, "dozeTimeTick 执行失败：${it.message}") }
    }

    /**
     * 真机 dex 实测：DozeUi$$ExternalSyntheticLambda0 是 PUBLIC FINAL SYNTHETIC、
     * 只有公有字段 f$0: DozeServiceHost、Direct methods 为空（零构造器）。
     * 所以三种形态依次尝试：带参构造 → 无参构造 + 写 f$0 → Unsafe 免构造 + 写 f$0。
     */
    private fun createTickRunnable(tickClass: Class<*>, host: Any): Runnable {
        runCatching {
            tickClass.getDeclaredConstructor(host.javaClass)
                .apply { isAccessible = true }
                .newInstance(host) as Runnable
        }.getOrNull()?.let { return it }

        val field: Field = tickClass.getDeclaredField("f\$0").apply { isAccessible = true }
        runCatching {
            val ctor = tickClass.getDeclaredConstructor().apply { isAccessible = true }
            (ctor.newInstance() as Runnable).also { field.set(it, host) }
        }.getOrNull()?.let { return it }

        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val theUnsafe = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val allocate = unsafeClass.getDeclaredMethod("allocateInstance", Class::class.java)
            .apply { isAccessible = true }
        val instance = allocate.invoke(theUnsafe, tickClass)
        field.set(instance, host)
        return instance as Runnable
    }

    private class VisibilityHook : Hooker {
        override fun intercept(chain: Chain): Any? {
            val result = chain.proceed()
            runCatching {
                val view = chain.thisObject as? FrameLayout ?: return@runCatching
                val visibility = chain.args.firstOrNull() as? Int ?: return@runCatching
                if (visibility == View.VISIBLE) onVisible(view) else onHidden(view)
            }.onFailure { HookLogger.e(TAG, "处理 AodView.setVisibility 异常", it) }
            return result
        }
    }

    private fun onVisible(aodView: FrameLayout) {
        aodShown = true
        lastText = null
        hostRef = WeakReference(aodView)
        ensureOverlay(aodView)
        scheduleNext()
        HookLogger.i(
            TAG,
            "息屏面板出现：h=${aodView.height} w=${aodView.width} " +
                "children=${aodView.childCount} enabled=${isEnabled()} wakeLock=${dozeHost.get() != null}"
        )
    }

    private fun onHidden(@Suppress("UNUSED_PARAMETER") aodView: FrameLayout) {
        aodShown = false
        lastText = null
        overlayRef?.get()?.let { if (it.visibility != View.GONE) it.visibility = View.GONE }
    }

    private fun currentText(): String =
        LyriconDataBridge.currentLyric?.takeIf { it.isNotBlank() } ?: ""

    private fun currentNext(): String =
        LyriconDataBridge.currentNextLyricLine?.text?.takeIf { it.isNotBlank() } ?: ""

    private fun isEnabled(): Boolean =
        runCatching { prefs?.getBoolean(KEY_AOD_LYRIC, false) ?: false }.getOrDefault(false)

    private fun acquireWakeLock(ctx: Context) {
        if (wakeLock == null) {
            wakeLock = runCatching {
                ctx.getSystemService(PowerManager::class.java)
                    .newWakeLock(DRAW_WAKE_LOCK_LEVEL, "lyricon:aod-draw")
                    .apply { setReferenceCounted(false) }
            }.getOrNull()
        }
        runCatching { wakeLock?.acquire(DRAW_WAKE_LOCK_TIMEOUT_MS) }
    }

    private fun ensureOverlay(aodView: FrameLayout) {
        val existing = overlayRef?.get()
        if (existing != null && existing.parent === aodView) return
        val ctx = aodView.context ?: return

        val line = TextView(ctx).apply {
            tag = TAG_LINE
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MARQUEE
            marqueeRepeatLimit = -1
            isSingleLine = true
        }
        val next = TextView(ctx).apply {
            tag = TAG_NEXT
            setTextColor(0xCCFFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val root = FrameLayout(ctx).apply {
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(
                line,
                FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                    bottomMargin = (dp(ctx, 44f)).toInt()
                }
            )
            addView(
                next,
                FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                    bottomMargin = (dp(ctx, 20f)).toInt()
                }
            )
            visibility = View.GONE
        }
        val lp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM
        )
        lp.bottomMargin = (aodView.height * BOTTOM_RATIO).toInt()
        runCatching {
            aodView.addView(root, lp)
        }.onFailure { e ->
            HookLogger.e(TAG, "歌词层塞进 AOD 面板失败", e)
            return
        }
        overlayRef = WeakReference(root)
        acquireWakeLock(ctx)
        HookLogger.i(TAG, "歌词层已挂载：panel=${aodView.javaClass.simpleName} h=${aodView.height}")
    }

    private fun dp(ctx: Context, v: Float): Float = v * ctx.resources.displayMetrics.density

    private fun tick() {
        val root = overlayRef?.get() ?: return
        if (!aodShown) return

        val line = root.findViewWithTag<TextView>(TAG_LINE) ?: return
        val nextView = root.findViewWithTag<TextView>(TAG_NEXT) ?: return
        val ctx = root.context ?: return

        if (!isEnabled()) {
            if (root.visibility != View.GONE) root.visibility = View.GONE
            return
        }
        val text = currentText()
        if (text.isEmpty()) {
            if (root.visibility != View.GONE) root.visibility = View.GONE
            lastText = null
            return
        }
        val next = currentNext()
        if (text == lastText && root.visibility == View.VISIBLE) {
            if (nextView.text.toString() != next) nextView.text = next
            return
        }
        lastText = text
        line.text = text
        nextView.text = next
        if (root.visibility != View.VISIBLE) root.visibility = View.VISIBLE
        root.invalidate()
        (root.parent as? View)?.invalidate()
        acquireWakeLock(ctx)
        requestAodFrameRefresh()
        HookLogger.d(TAG, "息屏歌词更新：$text")
    }
}
