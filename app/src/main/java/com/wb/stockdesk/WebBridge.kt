package com.wb.stockdesk

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.Toast

/**
 * 注入到 window.AndroidBridge 的原生桥。
 *
 * 关键说明：
 *  - `@JavascriptInterface` 注解从 API 17 起才被 WebView 识别并允许 JS 反射调用，
 *    低于 17（例如 16）会无视该注解并暴露所有 public 方法。本工程 minSdk = 24，
 *    因此注解必然生效，只有标注的方法能被 JS 调用。
 *  - 所有方法都在 WebView 的 JavaBridge 线程被调用，涉及 UI 的操作必须切回主线程。
 *  - 文件选择依赖宿主 Activity 的 ActivityResultLauncher，由 MainActivity.requestFilePick() 兜住。
 *  - 任何异常都不向 JS 抛出（抛出会让 JS 侧拿到 undefined 并断掉链路），统一吞掉并落日志。
 */
class WebBridge(
    private val activity: Activity,
    private val webView: WebView
) {

    companion object {
        private const val TAG = "WB"
        /** SharedPreferences 文件名 */
        private const val PREFS_NAME = "wb_store"
        /** 键统一加前缀，避免和宿主其它模块冲突 */
        private const val KEY_PREFIX = "wb_"
        /** 单条 JSON 上限 2MB，防止一口气把内存写爆 */
        private const val MAX_JSON_LENGTH = 2 * 1024 * 1024
        /** toast 文本上限 */
        private const val MAX_TOAST_LENGTH = 500
    }

    private val prefs: SharedPreferences by lazy {
        activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    // ------------------------------------------------------------------
    // 版本 / 网络
    // ------------------------------------------------------------------

    /** 返回宿主 App 的 versionName，供 HTML 侧展示 */
    @JavascriptInterface
    fun getVersion(): String {
        return try {
            BuildConfig.VERSION_NAME
        } catch (t: Throwable) {
            Log.e(TAG, "getVersion 失败: ${t.message}", t)
            ""
        }
    }

    /**
     * 是否真正可上网。
     * 只用 activeNetwork 不够：连着 Wi-Fi 但门户未认证时它也是 true，
     * 因此额外要求 NET_CAPABILITY_VALIDATED。
     */
    @JavascriptInterface
    fun isOnline(): Boolean {
        return try {
            val manager = activity.getSystemService(Context.CONNECTIVITY_SERVICE)
                    as? ConnectivityManager ?: return false
            val network = manager.activeNetwork ?: return false
            val caps = manager.getNetworkCapabilities(network) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        } catch (t: Throwable) {
            Log.e(TAG, "isOnline 失败: ${t.message}", t)
            false
        }
    }

    // ------------------------------------------------------------------
    // localStorage 兜底存储
    // ------------------------------------------------------------------

    /**
     * 写入一条 JSON 快照。
     * file:// 页面在 Chromium 98+ 默认关闭 localStorage（部分 ROM 更早），
     * HTML 侧检测到 localStorage 不可用时改走这里落 SharedPreferences。
     */
    @JavascriptInterface
    fun saveJson(key: String, json: String) {
        try {
            if (key.isBlank()) {
                Log.w(TAG, "saveJson: key 为空，已忽略")
                return
            }
            if (json.length > MAX_JSON_LENGTH) {
                Log.w(TAG, "saveJson: 内容过大（${json.length} 字符），已忽略 key=$key")
                return
            }
            val ok = prefs.edit()
                .putString(normalizeKey(key), json)
                .commit()
            Log.d(TAG, "saveJson key=$key bytes=${json.length} ok=$ok")
        } catch (t: Throwable) {
            Log.e(TAG, "saveJson 失败 key=$key", t)
        }
    }

    /** 读回一条 JSON 快照；没有则返回 null（JS 侧会拿到 null） */
    @JavascriptInterface
    fun loadJson(key: String): String? {
        return try {
            if (key.isBlank()) {
                return null
            }
            prefs.getString(normalizeKey(key), null)
        } catch (t: Throwable) {
            Log.e(TAG, "loadJson 失败 key=$key", t)
            null
        }
    }

    /** 列出所有已存的键（去掉 wb_ 前缀），方便 HTML 侧做迁移 */
    @JavascriptInterface
    fun listKeys(): String {
        return try {
            val keys = prefs.all.keys
                .filter { it.startsWith(KEY_PREFIX) }
                .map { it.removePrefix(KEY_PREFIX) }
            keys.joinToString(separator = ",")
        } catch (t: Throwable) {
            Log.e(TAG, "listKeys 失败", t)
            ""
        }
    }

    /** 删除单条快照 */
    @JavascriptInterface
    fun removeJson(key: String) {
        try {
            prefs.edit().remove(normalizeKey(key)).apply()
        } catch (t: Throwable) {
            Log.e(TAG, "removeJson 失败 key=$key", t)
        }
    }

    // ------------------------------------------------------------------
    // UI 交互
    // ------------------------------------------------------------------

    /** 轻提示 */
    @JavascriptInterface
    fun toast(msg: String) {
        val text = msg.take(MAX_TOAST_LENGTH)
        runOnUiThread {
            try {
                Toast.makeText(activity.applicationContext, text, Toast.LENGTH_SHORT).show()
            } catch (t: Throwable) {
                Log.e(TAG, "toast 失败: $text", t)
            }
        }
    }

    /**
     * 打开系统文件选择器（text/*）。
     * 结果通过 evaluateJavascript 回调：window.__onFilePicked('<content-uri>')，
     * 用户取消时回调空串。
     */
    @JavascriptInterface
    fun pickFile() {
        runOnUiThread {
            try {
                val host = activity
                if (host is MainActivity) {
                    host.requestFilePick()
                } else {
                    Log.w(TAG, "pickFile: 宿主不是 MainActivity，无法启动选择器")
                }
            } catch (t: Throwable) {
                Log.e(TAG, "pickFile 失败", t)
            }
        }
    }

    /** 纯文本分享 */
    @JavascriptInterface
    fun share(text: String) {
        runOnUiThread {
            try {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, text)
                }
                val chooser = Intent.createChooser(send, activity.getString(R.string.toast_share_title))
                chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                activity.startActivity(chooser)
                Log.d(TAG, "share 已发起，长度=${text.length}")
            } catch (t: Throwable) {
                Log.e(TAG, "share 失败", t)
            }
        }
    }

    /**
     * 用外部应用打开链接。
     * 只允许 http/https，阻止 file:// 与自定义 scheme 被 JS 借道拉起其它应用。
     */
    @JavascriptInterface
    fun openUrl(url: String) {
        try {
            val uri = Uri.parse(url)
            val scheme = uri.scheme?.lowercase()
            if (scheme != "http" && scheme != "https") {
                Log.w(TAG, "openUrl 被拒绝，scheme=$scheme url=$url")
                return
            }
            runOnUiThread {
                try {
                    val intent = Intent(Intent.ACTION_VIEW, uri)
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    activity.startActivity(intent)
                } catch (t: Throwable) {
                    Log.e(TAG, "openUrl 启动失败 url=$url", t)
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "openUrl 解析失败 url=$url", t)
        }
    }

    // ------------------------------------------------------------------
    // 内部工具
    // ------------------------------------------------------------------

    private fun normalizeKey(key: String): String =
        if (key.startsWith(KEY_PREFIX)) key else KEY_PREFIX + key

    private fun runOnUiThread(block: () -> Unit) {
        activity.runOnUiThread {
            try {
                // WebView 已销毁（Activity finishing）时不再回调 JS，避免空指针；
                // Toast / 分享这类不依赖 WebView 的动作仍然照常执行
                if (!webView.isAttachedToWindow) {
                    Log.d(TAG, "WebView 已脱离窗口，UI 动作照常执行")
                }
                block()
            } catch (t: Throwable) {
                Log.e(TAG, "UI 任务执行失败", t)
            }
        }
    }
}