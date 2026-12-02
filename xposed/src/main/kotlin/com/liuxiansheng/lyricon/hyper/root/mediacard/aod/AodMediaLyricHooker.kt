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
 * 只挂 View 不够：doze 下不持 draw wake lock 就不提交新帧，所以自己管两件事：
 *  1) newWakeLock(0x80) 并在内容变化时 acquire(1s)；
 *  2) 用 DozeUi.scheduleTimeTick()（官方入口，AOD 自己每分钟就是这么刷的）请求重绘，
 *     拿不到时退回 dozeTimeTick。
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
import android.widget.LinearLayout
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
    private const val DOZE_UI_CLASS = "com.android.systemui.doze.DozeUi"
    private const val INJECTOR_CLASS = "com.android.keyguard.injector.DozeServiceHostInjector"

    private const val KEY_AOD_LYRIC = "key_hook_enable_aod_lyric"

    /** 设置页「锁屏与息屏」独立分组里的样式项（与 app 侧 AodPrefs 对应） */
    private const val KEY_AOD_LINE_COUNT = "key_aod_line_count"
    private const val KEY_AOD_ALIGN = "key_aod_align"
    private const val KEY_AOD_SIZE = "key_aod_size"
    private const val KEY_AOD_POSITION = "key_aod_position"
    private const val KEY_AOD_SHOW_NEXT = "key_aod_show_next"
    private const val KEY_AOD_KEEP_ALIVE = "key_aod_keep_alive"

    /** 配色模式：0 纯白 / 1 暖白 / 2 冰蓝 / 3 彩虹渐变 / 4 跟随封面 */
    private const val KEY_AOD_COLOR_MODE = "key_aod_color_mode"

    /** 逐字填充：唱到哪填到哪 */
    private const val KEY_AOD_KARAOKE = "key_aod_karaoke"

    /** 顶部信息：0 不显示 / 1 歌名+歌手 / 2 只歌名 / 3 只歌手 */
    private const val KEY_AOD_HEADER = "key_aod_header"

    private const val DRAW_WAKE_LOCK_LEVEL = 0x80
    private const val DRAW_WAKE_LOCK_TIMEOUT_MS = 1_000L

    private const val POLL_WITH_LYRIC_MS = 200L
    private const val POLL_NO_LYRIC_MS = 500L

    /** 逐字填充开启时的刷新间隔：细一点，填色才连贯 */
    private const val POLL_KARAOKE_MS = 110L

    /** 保活请求间隔（AOD 维持亮起） */
    private const val KEEP_ALIVE_INTERVAL_MS = 5_000L

    /** 不在 AOD 时的轮询间隔（等系统把面板挂出来） */
    private const val IDLE_POLL_MS = 600L

    /** 歌词层距面板底部的比例（0=偏上，2=偏下） */
    private val BOTTOM_RATIOS = floatArrayOf(0.50f, 0.34f, 0.18f)

    private const val TAG_LINE = "lyricon_aod_line"
    private const val TAG_NEXT = "lyricon_aod_next"
    private const val TAG_HEADER = "lyricon_aod_header"

    private var module: XposedModule? = null
    private var prefs: SharedPreferences? = null

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    private var overlayRef: WeakReference<FrameLayout>? = null
    private var released = false

    /** 暂停且没有歌词时把歌词层整块拆掉，息屏画面回到系统原样 */
    private fun releaseOverlay(reason: String) {
        if (released) return
        released = true
        val root = overlayRef?.get()
        if (root != null) {
            (root.parent as? ViewGroup)?.removeView(root)
            HookLogger.i(TAG, "歌词层已释放：$reason")
        }
        overlayRef = null
        lastText = null
        lastStyleKey = null
        // 注意：不能清 mediaNotPlayingSince。
        // 清了等于把防抖窗口重置成"刚停播 0 毫秒"，下一拍 stablePlaying() 又返回 true，
        // 于是 释放→挂载→释放 死循环，屏幕上就是一闪一闪。
        invalidatePlayingCache()
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
    }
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

    /** DozeUi：提供官方的 scheduleTimeTick()，比反射合成 lambda 干净 */
    @Volatile
    private var dozeUi: WeakReference<Any?> = WeakReference(null)

    /** DozeServiceHostInjector：持有 fireAodStateInternal(boolean) 与 AOD 位置 */
    @Volatile
    private var injector: WeakReference<Any?> = WeakReference(null)

    private var lastKeepAliveAt = 0L

    private val ticker = object : Runnable {
        override fun run() {
            pollScheduled = false
            if (!running) return
            runCatching { tick() }.onFailure { HookLogger.e(TAG, "息屏歌词刷新异常", it) }
            // 不管当前有没有 AOD，都要继续轮询：AOD 面板是系统复用/随时出现的
            scheduleNext()
        }
    }

    private fun scheduleNext() {
        if (pollScheduled) return
        // 功能关着就彻底停跑：不轮询、不读偏好、不持有唤醒锁；等下次 AOD 面板出现（onVisible）再拉起
        if (!isEnabled()) {
            HookLogger.i(TAG, "息屏歌词已关闭，停止轮询")
            return
        }
        pollScheduled = true
        mainHandler.postDelayed(
            ticker,
            if (aodShown) {
                when {
                    currentText().isEmpty() -> POLL_NO_LYRIC_MS
                    prefBool(KEY_AOD_KARAOKE, false) -> POLL_KARAOKE_MS
                    else -> POLL_WITH_LYRIC_MS
                }
            } else {
                IDLE_POLL_MS
            }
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
            mainHandler.post { scheduleNext() }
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

    /**
     * 捕获 AOD 内部两个关键实例（真机 dex 已确认符号存在）：
     *  - com.android.systemui.doze.DozeUi.scheduleTimeTick()  —— 官方请求 AOD 时间刻度/重绘
     *  - com.android.keyguard.injector.DozeServiceHostInjector
     *      .fireAodStateInternal(boolean)                      —— 让系统维持/拉起 AOD
     */
    fun hookAodInternals(xposedModule: XposedModule, classLoader: ClassLoader) {
        hookCtor(xposedModule, classLoader, DOZE_UI_CLASS) {
            dozeUi = WeakReference(it)
            HookLogger.i(TAG, "已捕获 DozeUi，可用官方 scheduleTimeTick")
        }
        // 构造器抓不到时的兜底：DozeUi 的实例方法 setDozeMachine 一定会被调
        runCatching {
            val clazz = classLoader.loadClass(DOZE_UI_CLASS)
            val method = clazz.getDeclaredMethod(
                "setDozeMachine",
                classLoader.loadClass("com.android.systemui.doze.DozeMachine")
            )
            xposedModule.deoptimize(method)
            xposedModule.hook(method).intercept(object : Hooker {
                override fun intercept(chain: Chain): Any? {
                    chain.thisObject?.let {
                        if (dozeUi.get() !== it) {
                            dozeUi = WeakReference(it)
                            HookLogger.i(TAG, "已通过 setDozeMachine 捕获 DozeUi")
                        }
                    }
                    return chain.proceed()
                }
            })
        }.onFailure { HookLogger.w(TAG, "setDozeMachine hook 失败：${it.message}") }
        hookCtor(xposedModule, classLoader, INJECTOR_CLASS) {
            injector = WeakReference(it)
            HookLogger.i(TAG, "已捕获 DozeServiceHostInjector，可请求 AOD 保活")
        }
        runCatching {
            val clazz = classLoader.loadClass(INJECTOR_CLASS)
            val method = clazz.getDeclaredMethod("setAodVisibility")
            xposedModule.deoptimize(method)
            xposedModule.hook(method).intercept(object : Hooker {
                override fun intercept(chain: Chain): Any? = chain.proceed()
            })
        }.onFailure { HookLogger.w(TAG, "setAodVisibility hook 失败：${it.message}") }
    }

    private const val DRIFT_INTERVAL_MS = 90_000L
    private const val DRIFT_STEP_PX = 2f
    private const val DRIFT_MAX_PX = 8f

    /** 防烧屏：每 90 秒挪 2px，来回慢慢爬，最多 ±8px；所有写 translationY 的入口统一走这里 */
    private fun driftTick() {
        val root = overlayRef?.get() ?: return
        val now = android.os.SystemClock.elapsedRealtime()
        if (nextDriftAt == 0L) nextDriftAt = now + DRIFT_INTERVAL_MS
        if (now >= nextDriftAt) {
            nextDriftAt = now + DRIFT_INTERVAL_MS
            driftAccumY += driftDirY * DRIFT_STEP_PX
            if (driftAccumY >= DRIFT_MAX_PX) {
                driftAccumY = DRIFT_MAX_PX
                driftDirY = -1
            } else if (driftAccumY <= -DRIFT_MAX_PX) {
                driftAccumY = -DRIFT_MAX_PX
                driftDirY = 1
            }
        }
        val target = driftAccumY + avoidY
        val cur = root.translationY
        if (kotlin.math.abs(target - cur) > 0.5f) {
            // 每拍最多挪 1.2px，肉眼看到的是"慢慢爬"，不会突然跳
            root.translationY = cur + (target - cur).coerceIn(-1.2f, 1.2f)
        }
    }

    private var driftAccumY = 0f
    private var driftDirY = 1
    private var nextDriftAt = 0L
    private var avoidY = 0f

    private fun hookCtor(
        xposedModule: XposedModule,
        classLoader: ClassLoader,
        className: String,
        onInstance: (Any) -> Unit
    ) {
        val clazz = runCatching { classLoader.loadClass(className) }.getOrNull()
        if (clazz == null) {
            HookLogger.w(TAG, "未找到 $className")
            return
        }
        var hooked = 0
        clazz.declaredConstructors.forEach { ctor ->
            runCatching {
                ctor.isAccessible = true
                xposedModule.deoptimize(ctor)
                xposedModule.hook(ctor).intercept(object : Hooker {
                    override fun intercept(chain: Chain): Any? {
                        val result = chain.proceed()
                        chain.thisObject?.let(onInstance)
                        return result
                    }
                })
                hooked++
            }.onFailure { HookLogger.w(TAG, "$className 构造器 hook 失败：${it.message}") }
        }
        HookLogger.i(TAG, "$className 构造器已挂：$hooked")
    }


    private fun requestAodFrameRefresh() {
        val now = android.os.SystemClock.elapsedRealtime()
        // 逐字填充要更密的帧，正常文字刷新保持原来的节流
        val minGap = if (prefBool(KEY_AOD_KARAOKE, false)) 80L else 150L
        if (now - lastFrameTickAt < minGap) return
        lastFrameTickAt = now

        // 1) 官方入口：DozeUi.scheduleTimeTick()，AOD 自己每分钟就是这么刷的
        dozeUi.get()?.let { ui ->
            runCatching {
                ui.javaClass.getDeclaredMethod("scheduleTimeTick")
                    .apply { isAccessible = true }
                    .invoke(ui)
            }.onFailure { HookLogger.w(TAG, "scheduleTimeTick 失败：${it::class.java.simpleName} ${it.message}") }
            return
        }

        // 2) 兜底：DozeUi$$ExternalSyntheticLambda0
        val host = dozeHost.get() ?: return
        val cl = host.javaClass.classLoader ?: return
        val tickClass = runCatching { cl.loadClass(DOZE_TICK_CLASS) }.getOrNull() ?: return
        runCatching {
            createTickRunnable(tickClass, host).run()
        }.onFailure { HookLogger.w(TAG, "dozeTimeTick 执行失败：${it::class.java.simpleName} ${it.message}") }
    }

    /**
     * 请求系统把 AOD 维持在亮起状态。
     * 真机符号：DozeServiceHostInjector.fireAodStateInternal(boolean)。
     * 只在歌词可见时按间隔调，避免无限请求导致系统动画/耗电异常。
     */
    private fun keepAodAwake() {
        val inst = injector.get() ?: return
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastKeepAliveAt < KEEP_ALIVE_INTERVAL_MS) return
        lastKeepAliveAt = now
        runCatching {
            inst.javaClass
                .getDeclaredMethod("fireAodStateInternal", Boolean::class.javaPrimitiveType)
                .apply { isAccessible = true }
                .invoke(inst, true)
        }.onFailure {
            HookLogger.w(TAG, "fireAodStateInternal 失败：${it::class.java.simpleName} ${it.message}")
        }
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
        // 功能关着：不建视图、不排轮询，一次多余的动作都不做
        if (!isEnabled()) return
        ensureOverlay(aodView)
        scheduleNext()
    }

    private fun onHidden(@Suppress("UNUSED_PARAMETER") aodView: FrameLayout) {
        aodShown = false
        lastText = null
        overlayRef?.get()?.let {
            if (it.visibility != View.GONE) it.visibility = View.GONE
        }
    }

    private fun currentText(): String =
        LyriconDataBridge.currentLyric?.takeIf { it.isNotBlank() } ?: ""

    private fun currentNext(): String =
        LyriconDataBridge.currentNextLyricLine?.text?.takeIf { it.isNotBlank() } ?: ""

    private fun isEnabled(): Boolean = prefBool(KEY_AOD_LYRIC, false)

    private fun prefBool(key: String, def: Boolean): Boolean =
        runCatching { prefs?.getBoolean(key, def) ?: def }.getOrDefault(def)

    private fun prefInt(key: String, def: Int): Int =
        runCatching { prefs?.getInt(key, def) ?: def }.getOrDefault(def)

    private fun bottomRatio(): Float =
        BOTTOM_RATIOS[prefInt(KEY_AOD_POSITION, 2).coerceIn(0, 2)]

    /** 字体档位：小 / 标准 / 大 / 超大 */
    private fun lineTextSizeSp(): Float =
        floatArrayOf(16f, 20f, 24f, 28f)[prefInt(KEY_AOD_SIZE, 1).coerceIn(0, 3)]

    private fun lineGravity(): Int =
        when (prefInt(KEY_AOD_ALIGN, 1).coerceIn(0, 2)) {
            0 -> Gravity.START
            2 -> Gravity.END
            else -> Gravity.CENTER_HORIZONTAL
        }

    /** 样式指纹：只有设置变了才重设，避免每拍写布局 */
    private var lastStyleKey: String? = null

    /** 逐字进度日志的十分位缓存，避免每拍刷屏 */

    private fun applyStyle(root: FrameLayout) {
        val line = root.findViewWithTag<AodLyricTextView>(TAG_LINE) ?: return
        val nextView = root.findViewWithTag<TextView>(TAG_NEXT) ?: return
        val lineCount = prefInt(KEY_AOD_LINE_COUNT, 2).coerceIn(1, 2)
        val showNext = prefBool(KEY_AOD_SHOW_NEXT, true)
        val align = prefInt(KEY_AOD_ALIGN, 1).coerceIn(0, 2)
        val size = prefInt(KEY_AOD_SIZE, 1).coerceIn(0, 3)
        val pos = prefInt(KEY_AOD_POSITION, 2).coerceIn(0, 2)
        val colorMode = prefInt(KEY_AOD_COLOR_MODE, 0).coerceIn(0, 4)
        val key = "$lineCount/$showNext/$align/$size/$pos/$colorMode"
        if (key == lastStyleKey) return
        lastStyleKey = key

        val sp = lineTextSizeSp()
        val ctx = root.context ?: return
        val metrics = ctx.resources.displayMetrics
        line.textSizePx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, metrics)
        nextView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp * 0.62f)
        root.findViewWithTag<TextView>(TAG_HEADER)?.setTextSize(
            TypedValue.COMPLEX_UNIT_SP,
            sp * 0.72f
        )
        val grav = lineGravity()
        line.alignMode = align
        nextView.gravity = grav
        val hPad = (dp(ctx, 20f)).toInt()
        line.setPadding(hPad, 0, hPad, 0)
        nextView.setPadding(hPad, 0, hPad, 0)
        nextView.visibility = if (lineCount >= 2 && showNext) View.VISIBLE else View.GONE

        (root.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            val panelHeight = (root.parent as? View)?.height ?: 0
            if (panelHeight > 0) {
                lp.bottomMargin = (panelHeight * bottomRatio()).toInt()
                root.layoutParams = lp
            }
        }
    }

    /** 当前配色：返回 (已唱色, 未唱色, 是否彩虹渐变)；未唱统一白色，和彩虹档一致 */
    private fun resolveColors(): Triple<Int, Int, Boolean> {
        val unplayed = 0xCCFFFFFF.toInt()
        return when (prefInt(KEY_AOD_COLOR_MODE, 0).coerceIn(0, 4)) {
            0 -> Triple(Color.WHITE, unplayed, false)
            1 -> Triple(0xFFFFF0D2.toInt(), unplayed, false)
            2 -> Triple(0xFFA9DCFF.toInt(), unplayed, false)
            3 -> Triple(Color.WHITE, unplayed, true)
            else -> {
                val accent = coverAccent()
                if (accent == 0) {
                    Triple(Color.WHITE, unplayed, false)
                } else {
                    Triple(accent, unplayed, false)
                }
            }
        }
    }

    private var coverColorSong: String? = null
    private var coverColorValue: Int = 0

    /**
     * 封面取色：从当前媒体会话的封面缩略图算平均色，再拉高亮度/饱和度。
     * 缓存按歌名失效，一首歌只算一次（每 200ms 重算会拖慢息屏刷新）。
     */
    private fun coverAccent(): Int {
        val song = LyriconDataBridge.currentSongName
        if (song.isNullOrBlank()) return coverColorValue
        if (song == coverColorSong) return coverColorValue
        coverColorSong = song
        coverColorValue = 0
        val ctx = overlayRef?.get()?.context ?: return 0
        runCatching {
            val msm = ctx.getSystemService("media_session") as? android.media.session.MediaSessionManager
                ?: return@runCatching
            val sessions = msm.getActiveSessions(null)
            for (session in sessions) {
                val md = session.metadata ?: continue
                val bmp = md.getBitmap(android.media.MediaMetadata.METADATA_KEY_ALBUM_ART)
                    ?: md.getBitmap(android.media.MediaMetadata.METADATA_KEY_ART)
                    ?: md.getBitmap(android.media.MediaMetadata.METADATA_KEY_DISPLAY_ICON)
                    ?: continue
                val scaled = android.graphics.Bitmap.createScaledBitmap(bmp, 12, 12, false)
                var r = 0
                var g = 0
                var b = 0
                var n = 0
                for (y in 0 until 12) {
                    for (x in 0 until 12) {
                        val p = scaled.getPixel(x, y)
                        if (((p ushr 24) and 0xFF) < 200) continue
                        r += (p shr 16) and 0xFF
                        g += (p shr 8) and 0xFF
                        b += p and 0xFF
                        n++
                    }
                }
                if (n == 0) continue
                val hsv = FloatArray(3)
                Color.colorToHSV(Color.rgb(r / n, g / n, b / n), hsv)
                // 息屏是黑底：太暗的封面色几乎看不见，统一抬亮度、保底饱和
                hsv[1] = hsv[1].coerceAtLeast(0.35f)
                hsv[2] = hsv[2].coerceIn(0.62f, 0.96f)
                coverColorValue = Color.HSVToColor(hsv)
                return@runCatching
            }
        }.onFailure { HookLogger.w(TAG, "封面取色失败：${it.javaClass.simpleName} ${it.message}") }
        return coverColorValue
    }

    /** 当前句已唱比例（逐字填充用）；关掉逐字或没有时间轴时整句视为唱完 */
    private fun lineProgress(): Float {
        if (!prefBool(KEY_AOD_KARAOKE, false)) return 1f
        val line = LyriconDataBridge.currentLyricLine ?: return 1f
        val begin = line.begin
        val end = line.end
        if (end <= begin) return 1f
        val pos = estimatedPosition()
        return ((pos - begin).toFloat() / (end - begin).toFloat()).coerceIn(0f, 1f)
    }

    /**
     * 真实逐字：歌词里带逐字/逐词时间时，算出"已唱到第几个字"（带小数）。
     * 没有逐字时间就返回 -1，交给控件按整句比例平均裁切（模拟逐字）。
     */
    private fun lineFillChars(): Float {
        if (!prefBool(KEY_AOD_KARAOKE, false)) return -1f
        val line = LyriconDataBridge.currentLyricLine ?: return -1f
        val words = line.words
        if (words.isNullOrEmpty()) return -1f
        var timed = false
        var total = 0
        for (w in words) {
            val len = w.text?.length ?: 0
            if (len > 0) {
                total += len
                if (w.begin > 0L || w.end > 0L) timed = true
            }
        }
        if (!timed || total <= 0) return -1f
        val pos = estimatedPosition()
        var chars = 0f
        for (w in words) {
            val len = w.text?.length ?: 0
            if (len <= 0) continue
            val b = w.begin
            val e = if (w.end > b) w.end else b
            when {
                pos >= e -> chars += len
                pos <= b -> Unit
                else -> chars += len * ((pos - b).toFloat() / (e - b).toFloat())
            }
        }
        return chars.coerceIn(0f, total.toFloat())
    }

    private var estLastPos = 0L
    private var estLastAt = 0L
    private var estPlaying = true
    private var estPlayingCheckedAt = 0L

    /**
     * 估算播放位置。
     *
     * 播放器进息屏后经常把位置回调降频甚至停几秒，直接拿 currentPosition 算进度就会
     * "填两三个词不动了，等回调来了再跳一下"。这里在位置没变时按系统流逝时间往前推，
     * 只在确认在播放时推（暂停不推，否则暂停也会继续填）。
     */
    private fun estimatedPosition(): Long {
        val raw = LyriconDataBridge.currentPosition
        val now = android.os.SystemClock.elapsedRealtime()
        if (raw != estLastPos) {
            estLastPos = raw
            estLastAt = now
            estPlaying = true
            return raw
        }
        if (estLastAt == 0L) {
            estLastAt = now
            return raw
        }
        if (!mediaActuallyPlaying()) return raw
        return raw + (now - estLastAt)
    }

    // ==== 播放判定：照搬状态栏/超级岛那套（已验证） ====
    private val PLAYING_QUERY_TTL_MS = 500L
    private val NOT_PLAYING_DEBOUNCE_MS = 500L
    private var playingQueryAt = 0L
    private var playingQueryValue = false
    private var mediaNotPlayingSince = 0L

    /** 实时播放态：直接查 MediaSession，要求 state==PLAYING 且 playbackState.isActive */
    private fun mediaActuallyPlaying(ctxArg: Context? = null): Boolean {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - playingQueryAt < PLAYING_QUERY_TTL_MS) return playingQueryValue
        playingQueryAt = now
        playingQueryValue = queryMediaActuallyPlaying(ctxArg)
        return playingQueryValue
    }

    /** 播放/暂停跳变时主动打洞，下一次查询立刻回源 */
    private fun invalidatePlayingCache() {
        playingQueryAt = 0L
    }

    private fun queryMediaActuallyPlaying(ctxArg: Context?): Boolean {
        return runCatching {
            val ctx = ctxArg ?: overlayRef?.get()?.context ?: return@runCatching false
            val msm = ctx.getSystemService(android.content.Context.MEDIA_SESSION_SERVICE)
                as? android.media.session.MediaSessionManager ?: return@runCatching false
            msm.getActiveSessions(null).any { token ->
                runCatching {
                    val controller = android.media.session.MediaController(ctx, token.sessionToken)
                    val ps = controller.playbackState
                    ps != null &&
                        ps.state == android.media.session.PlaybackState.STATE_PLAYING &&
                        ps.isActive
                }.getOrDefault(false)
            }
        }.getOrDefault(false)
    }

    /** 稳定播放判定：播放中，或刚停止仍在 500ms 防抖窗口内（避免切歌瞬间闪一下） */
    private fun stablePlaying(ctxArg: Context? = null): Boolean {
        if (mediaActuallyPlaying(ctxArg)) {
            mediaNotPlayingSince = 0L
            return true
        }
        val now = android.os.SystemClock.elapsedRealtime()
        if (mediaNotPlayingSince == 0L) mediaNotPlayingSince = now
        return now - mediaNotPlayingSince < NOT_PLAYING_DEBOUNCE_MS
    }

    private fun acquireWakeLock(ctx: Context) {
        if (wakeLock == null) {
            wakeLock = runCatching {
                ctx.getSystemService(PowerManager::class.java)
                    .newWakeLock(DRAW_WAKE_LOCK_LEVEL, "lyricon:aod-draw")
                    .apply { setReferenceCounted(false) }
            }.getOrNull()
        }
        runCatching { wakeLock?.acquire(DRAW_WAKE_LOCK_TIMEOUT_MS) }
            .onFailure { HookLogger.w(TAG, "draw wake lock 申请失败：${it::class.java.simpleName} ${it.message}") }
    }

    private var clockBottomBase: Int? = null
    /** 歌词顶部与时钟底边至少留这么多像素，防止覆盖 */
    private val MIN_CLOCK_GAP_PX = 140f

    /** 按系统时钟底边带动歌词：时钟下移多少，歌词下移多少；并保证最小间距 */
    private fun applyClockBottomFollow() {
        val root = overlayRef?.get() ?: return
        // 还没布局完（h=0 / 没挂上）时算出来的间距是假的，会让图层被推出去
        if (root.height <= 0 || root.width <= 0 || !root.isAttachedToWindow) return
        val bottom = readClockBottom() ?: return
        val base = clockBottomBase ?: run {
            clockBottomBase = bottom
            return
        }
        val drift = (bottom - base).coerceIn(-120, 240)
        val loc = IntArray(2)
        root.getLocationOnScreen(loc)
        val lyricTop = loc[1].toFloat()
        val gap = lyricTop - bottom
        // 只在不留神要压上时钟时才补一段避让，避让量也走 driftTick 的平滑推进
        avoidY = if (gap < MIN_CLOCK_GAP_PX) (MIN_CLOCK_GAP_PX - gap).coerceIn(0f, 240f) else 0f
    }

    private fun readClockBottom(): Int? {
        val clock = captureClockInjector() ?: return null
        return runCatching {
            clock.javaClass.getDeclaredMethod("getClockBottom").apply { isAccessible = true }
                .invoke(clock) as? Int
        }.getOrNull()
    }

    private var clockInjectorRef: Any? = null

    /** 拿到 DozeServiceHostInjector.keyguardClockInjector（读时钟底边要用） */
    private fun captureClockInjector(): Any? {
        clockInjectorRef?.let { return it }
        val inst = injector.get() ?: return null
        val obj = runCatching {
            inst.javaClass.getDeclaredField("keyguardClockInjector").apply { isAccessible = true }.get(inst)
        }.getOrNull() ?: return null
        clockInjectorRef = obj
        return obj
    }
    /**
     * 每拍核对系统真实的 AOD 面板（DozeServiceHostInjector.mAodView）。
     * 系统会复用/重建 AOD 视图，只靠 setVisibility 回调会漏挂，所以以真实视图状态为准。
     */
    private fun syncAodSurface() {
        val aodView = resolveAodView()
        if (aodView == null) {
            if (aodShown) {
                aodShown = false
                HookLogger.w(TAG, "取不到 AodView（字段缺失或尚未创建）")
            }
            return
        }
        val nowVisible = aodView.visibility == View.VISIBLE && aodView.isAttachedToWindow
        aodShown = nowVisible
        if (nowVisible) {
            if (!released) ensureOverlay(aodView)
            driftTick()
        }
    }

    private var aodViewField: Field? = null

    private fun resolveAodView(): FrameLayout? {
        val inst = injector.get() ?: return null
        val field = aodViewField ?: runCatching {
            inst.javaClass.getDeclaredField("mAodView").apply { isAccessible = true }
        }.getOrNull()?.also { aodViewField = it } ?: return null
        return runCatching { field.get(inst) as? FrameLayout }.getOrNull()
    }

    private fun ensureOverlay(aodView: FrameLayout) {
        val existing = overlayRef?.get()
        if (existing != null) {
            if (existing.parent !== aodView) {
                // 系统换了新的 AOD 面板：把老层搬过去，别每次新建
                (existing.parent as? ViewGroup)?.removeView(existing)
                val lp = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM
                )
                lp.bottomMargin = (aodView.height * bottomRatio()).toInt()
                runCatching { aodView.addView(existing, lp) }
                    .onFailure { HookLogger.e(TAG, "歌词层迁移失败", it) }
            }
            // 系统会在我们之后追加自己的全屏 AOD 内容容器，必须始终压到最上层
            val lastIndex = aodView.childCount - 1
            if (aodView.indexOfChild(existing) != lastIndex) {
                existing.bringToFront()
            }
            return
        }
        val ctx = aodView.context ?: return

        val header = AodHeaderView(ctx).apply {
            tag = TAG_HEADER
            setTextColor(0xCCFFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            visibility = View.GONE
        }
        val line = AodLyricTextView(ctx).apply {
            tag = TAG_LINE
            setPadding(0, 0, 0, 0)
            fillColor = Color.WHITE
            baseColor = 0x66FFFFFF
            alignMode = 1
            bold = true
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
                buildColumn(ctx, header, line, next),
                FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                    bottomMargin = (dp(ctx, 44f)).toInt()
                }
            )
            visibility = View.GONE
        }
        val lp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM
        )
        lp.bottomMargin = (aodView.height * bottomRatio()).toInt()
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

    /** 顶部信息：歌名 / 歌手，按设置组合 */
    private fun headerText(): String {
        val mode = prefInt(KEY_AOD_HEADER, 1).coerceIn(0, 3)
        if (mode == 0) return ""
        val title = LyriconDataBridge.currentSongName?.takeIf { it.isNotBlank() } ?: ""
        val artist = LyriconDataBridge.currentLyricMediaMetadata?.artist?.takeIf { it.isNotBlank() } ?: ""
        return when (mode) {
            2 -> title
            3 -> artist
            else -> listOf(title, artist).filter { it.isNotEmpty() }.joinToString(" · ")
        }
    }

    private fun updateHeader(view: TextView?) {
        if (view == null) return
        val want = headerText()
        if (want.isEmpty()) {
            if (view.visibility != View.GONE) view.visibility = View.GONE
            return
        }
        if (view.text.toString() != want) view.text = want
        if (view.visibility != View.VISIBLE) view.visibility = View.VISIBLE
    }

    /** 顶部信息 + 当前句 + 下一句，竖排成一列，避免手工算各自底部间距 */
    private fun buildColumn(
        ctx: Context,
        header: TextView,
        line: AodLyricTextView,
        next: TextView
    ): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        addView(
            header,
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(ctx, 8f).toInt() }
        )
        addView(line, LinearLayout.LayoutParams(-1, -2))
        addView(next, LinearLayout.LayoutParams(-1, -2))
    }

    private fun dp(ctx: Context, v: Float): Float = v * ctx.resources.displayMetrics.density

    private var lastSongSeen: String? = null

    private fun tick() {
        val probeCtx = overlayRef?.get()?.context ?: resolveAodView()?.context
        // 切歌时打洞，避免上一首浦存的播放态把新歌挡住
        val songNow = LyriconDataBridge.currentSongName
        if (songNow != lastSongSeen) {
            lastSongSeen = songNow
            invalidatePlayingCache()
            mediaNotPlayingSince = 0L
        }
        // 与状态栏/超级岛同一套：state==PLAYING && isActive，另外 500ms 防抖
        val playing = stablePlaying(probeCtx)
        // 停播（含暂停/取消播放）→ 整层释放，和超级岛的 clearAllViews 一致
        if (!playing) {
            releaseOverlay("未在播放")
            syncAodSurface()
            applyClockBottomFollow()
            return
        }
        released = false
        syncAodSurface()
        applyClockBottomFollow()
        val root = overlayRef?.get() ?: return
        if (!aodShown) {
            if (root.visibility != View.GONE) root.visibility = View.GONE
            return
        }

        val line = root.findViewWithTag<AodLyricTextView>(TAG_LINE) ?: return
        val nextView = root.findViewWithTag<TextView>(TAG_NEXT) ?: return
        val headerView = root.findViewWithTag<TextView>(TAG_HEADER)
        val ctx = root.context ?: return

        if (!isEnabled()) {
            if (root.visibility != View.GONE) root.visibility = View.GONE
            return
        }
        applyStyle(root)
        updateHeader(headerView)
        val text = currentText()
        if (text.isEmpty()) {
            if (root.visibility != View.GONE) root.visibility = View.GONE
            lastText = null
            return
        }
        val next = if (prefBool(KEY_AOD_SHOW_NEXT, true) &&
            prefInt(KEY_AOD_LINE_COUNT, 2).coerceIn(1, 2) >= 2
        ) currentNext() else ""
        // 保活：受「息屏保持亮起」开关控制；只要还有歌就保活（暂停状态也留着歌词）
        if (prefBool(KEY_AOD_KEEP_ALIVE, true)) keepAodAwake()

        // 配色 + 逐字进度：每拍都对齐一次，属性 setter 自带相等短路，不会反复重绘
        val (fill, base, gradient) = resolveColors()
        if (line.fillColor != fill) line.fillColor = fill
        if (line.baseColor != base) line.baseColor = base
        line.useGradient = gradient
        // 顶部歌名：跟随同一套配色，但整行常驻原色，不做逐字填充
        (headerView as? AodHeaderView)?.applyColor(
            fill,
            if (gradient) AodLyricTextView.RAINBOW_16 else null
        )
        val progress = lineProgress()
        line.progress = progress
        // 有逐字时间就走真逐字（按字推进），没有就退回整句平均分配
        line.fillChars = lineFillChars()
        val nextColor = (fill and 0x00FFFFFF) or 0xAA000000.toInt()
        if (nextView.currentTextColor != nextColor) nextView.setTextColor(nextColor)

        if (text == lastText && root.visibility == View.VISIBLE) {
            if (nextView.text.toString() != next) nextView.text = next
            if (progress < 1f && stablePlaying()) {
                // 逐字填充时文本没变也要出帧。
                // 只 invalidate 不出帧：doze 下没有 draw wake lock 时画面不会提交，
                // 表现就是"唱两三个词就冻住，等下一句才动"，所以这里必须补一次绘制锁。
                acquireWakeLock(ctx)
                line.invalidate()
                root.invalidate()
                requestAodFrameRefresh()
            }
            return
        }
        lastText = text
        line.lyric = text
        nextView.text = next
        if (root.visibility != View.VISIBLE) root.visibility = View.VISIBLE
        root.invalidate()
        (root.parent as? View)?.invalidate()
        acquireWakeLock(ctx)
        requestAodFrameRefresh()
    }
}



