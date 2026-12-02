/*
 * AOD 探测（仅测试工程用）
 * 目的：把 SystemUI 里 AOD / Doze 相关类的真实方法与字段打到日志，
 *      用来确定 fireAodState、寿命抑制、位置控制器等落点，避免凭猜写 hook。
 */

package com.liuxiansheng.lyricon.hyper.root.mediacard.aod

import com.liuxiansheng.lyricon.hyper.root.utils.HookLogger
import io.github.libxposed.api.XposedModule

object AodProbe {

    private const val TAG = "AodProbe"

    private val CLASSES = listOf(
        "com.android.systemui.statusbar.phone.DozeServiceHost",
        "com.android.keyguard.injector.DozeServiceHostInjector",
        "com.android.keyguard.widget.AodView",
        "com.android.systemui.doze.DozeUi"
    )

    fun dump(module: XposedModule, cl: ClassLoader) {
        CLASSES.forEach { name ->
            val clazz = runCatching { cl.loadClass(name) }.getOrNull()
            if (clazz == null) {
                HookLogger.w(TAG, "缺类 $name")
                return@forEach
            }
            HookLogger.i(
                TAG,
                "== $name 父类=${clazz.superclass?.name} 接口=${clazz.interfaces.joinToString { it.simpleName }}"
            )
            clazz.declaredMethods
                .sortedBy { it.name }
                .forEach { m ->
                    HookLogger.i(
                        TAG,
                        "  方法 ${m.name}(${m.parameterTypes.joinToString { it.simpleName }}) -> ${m.returnType.simpleName}"
                    )
                }
            clazz.declaredFields
                .filter {
                    val n = it.name.lowercase()
                    it.type.simpleName.contains("Controller") ||
                        n.contains("aod") || n.contains("doze") || n.contains("position") ||
                        n.contains("trans") || n.contains("offset") || n.contains("burn") ||
                        n.contains("shift") || n.contains("move") || n.contains("clock")
                }
                .forEach { f -> HookLogger.i(TAG, "  字段 ${f.name}: ${f.type.simpleName}") }
        }
        HookLogger.i(TAG, "AOD 探测结束")
    }
}
