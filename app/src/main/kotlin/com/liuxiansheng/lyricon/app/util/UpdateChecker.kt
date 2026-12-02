/*
 * 词岛 · 超级岛歌词 Xposed 模块（小米澎湃 OS / HyperOS）
 * 包名：io.github.liuxiansheng12369.chidao
 * Copyright 2026 liuxiansheng（刘先生）
 * 本文件为 词岛 自研实现。
 *
 * UpdateChecker：检查新版本。
 * 主源取 modules.lsposed.org 的模块 JSON（/module/<包名>.json）：国内可直达、无限流，
 * 里面 Release 的 tag 就是 <versionCode>-<versionName>，直接跟本地 versionCode 比。
 * 主源还没被站点抓取（404）时退回 GitHub API 的 releases 列表，字段名不同，单独解析。
 * 两个入口：启动时自动查（24 小时节流）、关于页手动点。任何失败都静默返回 null。
 */

package com.liuxiansheng.lyricon.app.util

import android.content.Context
import android.util.Log
import androidx.compose.runtime.mutableStateOf
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

object UpdateChecker {
    private const val TAG = "UpdateChecker"
    private const val MODULE_PKG = "io.github.liuxiansheng12369.chidao"
    private const val MODULE_JSON = "https://modules.lsposed.org/module/$MODULE_PKG.json"
    private const val MODULE_PAGE = "https://modules.lsposed.org/module/$MODULE_PKG"
    private const val GITHUB_RELEASES = "https://api.github.com/repos/Xposed-Modules-Repo/$MODULE_PKG/releases"
    /** 模块仓库的 Release 订阅源：无需登录、不限流，api.github.com 被限流时靠它 */
    private const val ATOM_MODULE = "https://github.com/Xposed-Modules-Repo/$MODULE_PKG/releases.atom"
    /** 主仓库的 Release 订阅源，tag 同样是 <versionCode>-<versionName> */
    private const val ATOM_MAIN = "https://github.com/liuxiansheng12369/chidao/releases.atom"
    private const val MODULE_REPO = "Xposed-Modules-Repo/$MODULE_PKG"
    private const val MAIN_REPO = "liuxiansheng12369/chidao"
    private const val PREFS = "update_check"
    private const val KEY_LAST_CHECK = "last_check_ms"
    private const val AUTO_INTERVAL_MS = 24L * 60L * 60L * 1000L
    private const val CONNECT_TIMEOUT = 6000
    private const val READ_TIMEOUT = 8000

    data class Update(
        /** 远端 versionCode（tag 里连字符前那一段） */
        val versionCode: Int,
        val versionName: String,
        /** Release 正文清洗后的摘要，可能为空 */
        val notes: String,
        /** 站内 CDN 直链（带签名，会过期） */
        val downloadUrl: String,
        /** GitHub 原始下载地址，签名链接失效时兜底 */
        val originalUrl: String,
        /** Release 页面，最终兜底入口 */
        val pageUrl: String,
        val sizeBytes: Long,
    )

    /** 最近一次查询是否真的拿到了一份可用数据（用来决定要不要记节流时间） */
    @Volatile
    private var lastFetchOk = false

    /** 最近一次查到的可用更新；首页/关于页直接读它，为 null 即表示"当前就是最新或没查到" */
    val result = mutableStateOf<Update?>(null)

    fun localVersionCode(context: Context): Int = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        @Suppress("DEPRECATION")
        info.versionCode
    }.getOrDefault(0)

    fun localVersionName(context: Context): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    }.getOrNull() ?: "unknown"

    fun lastCheckTime(context: Context): Long =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_LAST_CHECK, 0L)

    /** 启动自动检查用：距上次成功检查超过 24 小时才查 */
    fun shouldAutoCheck(context: Context): Boolean {
        val last = lastCheckTime(context)
        if (last <= 0L) return true
        return System.currentTimeMillis() - last >= AUTO_INTERVAL_MS
    }

    /**
     * 查询新版本。force=true 表示手动点「检查更新」，不看节流。
     * 返回 null = 没有更新或查询失败（两种情况对用户都表现为"已是最新"或静默）。
     */
    fun check(context: Context, force: Boolean): Update? {
        val localCode = localVersionCode(context)
        lastFetchOk = false
        val remote = runCatching { fetchLatest(localCode, force) }.getOrNull()
        if (remote != null || lastFetchOk) {
            // 拿到可用数据（有新版本，或确认已是最新）才记时间；
            // 网络失败 / 站点还没抓取都不记，下次启动还能再试
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply()
        }
        result.value = remote
        Log.i(
            TAG,
            if (remote == null) "检查更新：无可用新版本（本地 $localCode）"
            else "检查更新：发现 ${remote.versionName}（${remote.versionCode}），本地 $localCode"
        )
        return remote
    }

    /** 解析结果：parsed=false 表示这份数据读不了（404 / 结构不对），可以换源再试 */
    private class Parsed(val ok: Boolean, val update: Update?)

    private fun fetchLatest(localCode: Int, deep: Boolean): Update? {
        var best: Update? = null
        var gotData = false

        // 每个源的结论都单独打一行，查不到时一眼能看出是哪边没给
        fun consider(parsed: Parsed, label: String) {
            if (!parsed.ok) {
                Log.w(TAG, "$label：数据不可用")
                return
            }
            gotData = true
            val u = parsed.update
            if (u == null) {
                Log.i(TAG, "$label：无新版本")
                return
            }
            if (best == null || u.versionCode > best!!.versionCode) {
                best = u
                Log.i(TAG, "$label：新版 ${u.versionName}（${u.versionCode}）")
            } else {
                Log.i(TAG, "$label：${u.versionName}（${u.versionCode}）不比已找到的新")
            }
        }

        // 源 1：模块仓库站点 JSON（国内直达，但站点收录有延迟）
        get(MODULE_JSON)?.let { consider(parseModuleJson(it, localCode), "站点") }

        // 自动检查（每次打开 App）先问站点这一处；站点还没收录新版本时（best 仍为空）继续问仓库两边，
        // 否则刚发的版本在站点收录前永远查不出来。手动点「检查」则三处都比一遍。
        if (deep || best == null) {
            get(ATOM_MODULE, accept = "application/atom+xml", connectTimeoutMs = 3000)
                ?.let { consider(parseAtom(it, localCode, MODULE_REPO), "模块仓库") }
            get(ATOM_MAIN, accept = "application/atom+xml", connectTimeoutMs = 3000)
                ?.let { consider(parseAtom(it, localCode, MAIN_REPO), "主仓库") }
            // 订阅源也拿不到时，最后试一次 GitHub API（可能被限流）
            if (best == null && !gotData) {
                get(GITHUB_RELEASES, accept = "application/vnd.github+json")
                    ?.let { consider(parseGithubJson(it, localCode), "GitHub API") }
            }
        }

        if (gotData) lastFetchOk = true
        return best
    }

    private fun parseModuleJson(json: String, localCode: Int): Parsed {
        return runCatching {
            val root = JSONObject(json)
            val releases = root.optJSONArray("releases") ?: return@runCatching Parsed(false, null)
            var best: Update? = null
            for (i in 0 until releases.length()) {
                val r = releases.optJSONObject(i) ?: continue
                if (r.optBoolean("isDraft") || r.optBoolean("isPrerelease")) continue
                val tag = r.optString("tagName").trim()
                val code = tag.substringBefore('-').toIntOrNull() ?: continue
                if (code <= localCode) continue
                val name = tag.substringAfter('-', "").ifBlank { r.optString("name") }.ifBlank { code.toString() }

                var download = ""
                var original = ""
                var size = 0L
                val assets = r.optJSONArray("releaseAssets")
                if (assets != null) {
                    for (j in 0 until assets.length()) {
                        val a = assets.optJSONObject(j) ?: continue
                        val assetName = a.optString("name")
                        if (!assetName.endsWith(".apk", ignoreCase = true)) continue
                        if (assets.length() > 1 && !assetName.contains("arm64", ignoreCase = true)) continue
                        download = a.optString("downloadUrl")
                        original = a.optString("originalDownloadUrl")
                        size = a.optLong("size", 0L)
                        break
                    }
                }
                if (download.isBlank() && original.isBlank()) continue

                val candidate = Update(
                    versionCode = code,
                    versionName = name,
                    notes = cleanNotes(r.optString("descriptionHTML")),
                    downloadUrl = download,
                    originalUrl = original,
                    pageUrl = r.optString("url").ifBlank { MODULE_PAGE },
                    sizeBytes = size,
                )
                if (best == null || candidate.versionCode > best.versionCode) best = candidate
            }
            Parsed(true, best)
        }.getOrElse { t ->
            Log.w(TAG, "主源解析异常：${t.message}")
            Parsed(false, null)
        }
    }

    /**
     * 解析 GitHub 的 releases.atom（订阅源，不用登录也不限流）。
     * 每个 entry 的 link 里带着 tag，形如 /releases/tag/2907-2.6.0；
     * 正文在 content 里，是 HTML（有的还被转义过），交给 cleanNotes 收拾。
     */
    private fun parseAtom(xml: String, localCode: Int, repo: String): Parsed {
        return runCatching {
            var best: Update? = null
            val entryRe = Regex("<entry>(.*?)</entry>", RegexOption.DOT_MATCHES_ALL)
            val linkRe = Regex("<link[^>]*href=\"([^\"]*?/releases/tag/[^\"]+)\"")
            val contentRe = Regex("<content[^>]*>(.*?)</content>", RegexOption.DOT_MATCHES_ALL)
            for (m in entryRe.findAll(xml)) {
                val body = m.groupValues[1]
                val page = linkRe.find(body)?.groupValues?.get(1) ?: continue
                val tag = page.substringAfterLast("/releases/tag/", "").trim()
                if (tag.isBlank()) continue
                val code = tag.substringBefore('-').toIntOrNull() ?: continue
                if (code <= localCode) continue
                val name = tag.substringAfter('-', "").ifBlank { code.toString() }
                val html = contentRe.find(body)?.groupValues?.get(1) ?: ""
                val apk = "https://github.com/$repo/releases/download/$tag/Chidao-$tag.apk"
                val candidate = Update(
                    versionCode = code,
                    versionName = name,
                    notes = cleanNotes(html),
                    downloadUrl = apk,
                    originalUrl = page,
                    pageUrl = page,
                    sizeBytes = 0L,
                )
                if (best == null || candidate.versionCode > best.versionCode) best = candidate
            }
            Parsed(true, best)
        }.getOrElse { t ->
            Log.w(TAG, "订阅源解析异常：${t.message}")
            Parsed(false, null)
        }
    }

    private fun parseGithubJson(json: String, localCode: Int): Parsed {
        return runCatching {
            val arr = org.json.JSONArray(json)
            var best: Update? = null
            for (i in 0 until arr.length()) {
                val r = arr.optJSONObject(i) ?: continue
                if (r.optBoolean("draft") || r.optBoolean("prerelease")) continue
                val tag = r.optString("tag_name").trim()
                val code = tag.substringBefore('-').toIntOrNull() ?: continue
                if (code <= localCode) continue
                val name = tag.substringAfter('-', "").ifBlank { r.optString("name") }.ifBlank { code.toString() }

                var download = ""
                var size = 0L
                val assets = r.optJSONArray("assets")
                if (assets != null) {
                    for (j in 0 until assets.length()) {
                        val a = assets.optJSONObject(j) ?: continue
                        val assetName = a.optString("name")
                        if (!assetName.endsWith(".apk", ignoreCase = true)) continue
                        if (assets.length() > 1 && !assetName.contains("arm64", ignoreCase = true)) continue
                        download = a.optString("browser_download_url")
                        size = a.optLong("size", 0L)
                        break
                    }
                }
                if (download.isBlank()) continue

                val candidate = Update(
                    versionCode = code,
                    versionName = name,
                    notes = cleanNotes(r.optString("body")),
                    downloadUrl = "",
                    originalUrl = download,
                    pageUrl = r.optString("html_url").ifBlank { MODULE_PAGE },
                    sizeBytes = size,
                )
                if (best == null || candidate.versionCode > best.versionCode) best = candidate
            }
            Parsed(true, best)
        }.getOrElse { t ->
            Log.w(TAG, "GitHub 兜底解析异常：${t.message}")
            Parsed(false, null)
        }
    }

    private fun get(
        url: String,
        accept: String = "application/json",
        connectTimeoutMs: Int = CONNECT_TIMEOUT,
    ): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = connectTimeoutMs
                readTimeout = connectTimeoutMs + 2000
                requestMethod = "GET"
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Chidao-UpdateCheck")
                setRequestProperty("Accept", accept)
            }
            if (conn.responseCode != HttpURLConnection.HTTP_OK) {
                Log.w(TAG, "请求 $url 返回 ${conn.responseCode}")
                null
            } else {
                conn.inputStream.bufferedReader().use { it.readText() }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "请求 $url 失败：${t.javaClass.simpleName} ${t.message}")
            null
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    /**
     * 更新日志要能分段看：把 HTML / Markdown 收拾成带换行的纯文本，
     * 保留“增加 / 修改 / 修复”这些标题行和每条，只去掉装饰符号。
     */
    private fun cleanNotes(raw: String): String {
        if (raw.isBlank()) return ""
        var s = raw
        // 先反转义，再剥标签：atom 里的正文常常是被转义过的 HTML
        s = s.replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&#39;", "'").replace("&nbsp;", " ")
            .replace("&amp;", "&")
        s = s.replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
        s = s.replace(Regex("</(p|div|li|h[1-6]|tr)>", RegexOption.IGNORE_CASE), "\n")
        s = s.replace(Regex("<li[^>]*>", RegexOption.IGNORE_CASE), "- ")
        s = s.replace(Regex("<[^>]+>"), "")
        s = s.replace("\r", "")
        s = s.replace(Regex("(?m)^\\s{0,3}#{1,6}\\s*"), "")
        s = s.replace("**", "").replace("`", "")
        s = s.replace(Regex("[ \\t]+"), " ")
        s = s.replace(Regex("\\n\\s*\\n(\\s*\\n)+"), "\n\n")
        val out = s.trim()
        return if (out.length > 1200) out.take(1200) + "…" else out
    }
}