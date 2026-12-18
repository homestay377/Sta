package com.wb.stockdesk

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Message
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.RenderProcessGoneDetail
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import org.json.JSONObject

/**
 * StockDesk 外壳：全屏 WebView 承载 assets/index.html 单文件行情工作台。
 *
 * 布局完全由代码构建（不使用 XML 布局文件）：
 *   FrameLayout(root)
 *     ├── WebView        MATCH_PARENT × MATCH_PARENT，按 systemBars insets 设 padding
 *     └── View(progress) 高 2dp，贴顶，用 translationX 表示进度
 */
class MainActivity : AppCompatActivity() {

    private lateinit var rootView: FrameLayout
    private lateinit var webView: WebView
    private lateinit var progressBar: View
    private lateinit var bridge: WebBridge

    /** 双击退出的第一次按压时间戳 */
    private var lastBackPressedAt = 0L

    /** 当前是否暗色主题，跟随系统 uiMode */
    private var isDarkTheme = false

    /** onCreate 之后是否已经灌过初始 URL（restoreState 场景下不再灌） */
    private var startUrlLoaded = false

    companion object {
        private const val TAG = "WB"
        private const val START_URL = "file:///android_asset/index.html"
        private const val EXIT_WINDOW_MS = 2000L
        private const val BRIDGE_NAME = "AndroidBridge"
        private const val PROGRESS_BAR_HEIGHT_DP = 2
    }

    /**
     * 文件选择器。结果统一以 JS 回调 window.__onFilePicked('<uri>') 返回，
     * 空串表示用户取消。
     */
    private val filePickerLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (!::webView.isInitialized) {
                return@registerForActivityResult
            }
            val payload = if (uri == null) "" else uri.toString()
            val js = "window.__onFilePicked && window.__onFilePicked(${JSONObject.quote(payload)})"
            runOnUiThread {
                try {
                    webView.evaluateJavascript(js, null)
                } catch (t: Throwable) {
                    Log.e(TAG, "回传选择结果失败: ${t.message}", t)
                }
            }
        }

    // ------------------------------------------------------------------
    // 生命周期
    // ------------------------------------------------------------------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 边到边：内容延伸到系统栏下方，insets 由我们手动消费
        WindowCompat.setDecorFitsSystemWindows(window, false)

        isDarkTheme = detectNightMode()
        buildLayout()
        configureWebSettings()
        installWebViewClient()
        installWebChromeClient()
        installDownloadListener()
        installBackHandler()
        applySystemBarAppearance()
        installWindowInsetsHandler()

        // 调试版才开 WebView 检查（chrome://inspect）
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)

        bridge = WebBridge(this, webView)
        webView.addJavascriptInterface(bridge, BRIDGE_NAME)

        if (savedInstanceState != null) {
            val restored = webView.restoreState(savedInstanceState)
            if (restored != null) {
                Log.d(TAG, "已恢复 WebView 历史状态")
                startUrlLoaded = true
            }
        }
        if (!startUrlLoaded) {
            webView.loadUrl(START_URL)
        }
    }

    override fun onStart() {
        super.onStart()
        Log.d(TAG, "onStart version=${BuildConfig.VERSION_NAME}")
    }

    override fun onResume() {
        super.onResume()
        if (::webView.isInitialized) {
            webView.onResume()
            // resumeTimers 是 WebView 的静态级计时器，会恢复所有 WebView 的 JS 定时器
            webView.resumeTimers()
        }
    }

    override fun onPause() {
        if (::webView.isInitialized) {
            webView.onPause()
            // 与 resumeTimers 配对，页面不可见时停掉 JS 定时器省电
            webView.pauseTimers()
        }
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::webView.isInitialized) {
            webView.saveState(outState)
        }
    }

    override fun onDestroy() {
        if (::webView.isInitialized) {
            try {
                rootView.removeView(webView)
                webView.stopLoading()
                webView.loadUrl("about:blank")
                webView.clearHistory()
                webView.removeAllViews()
                webView.setWebChromeClient(null)
                webView.setWebViewClient(WebViewClient())
                webView.destroy()
            } catch (t: Throwable) {
                Log.e(TAG, "销毁 WebView 异常: ${t.message}", t)
            }
        }
        if (::rootView.isInitialized) {
            rootView.removeAllViews()
        }
        // 注意：不调用 WebStorage.deleteAllData()，
        // 保留 localStorage / IndexedDB 里的离线行情快照
        super.onDestroy()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (!::webView.isInitialized) {
            return
        }
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            // clearCache(false) 只清内存缓存，不动磁盘缓存，避免丢离线数据
            webView.clearCache(false)
            Log.d(TAG, "onTrimMemory level=$level -> clearCache(false)")
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // manifest 里声明了 uiMode，这里手动重建系统栏外观
        isDarkTheme = (newConfig.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
        applySystemBarAppearance()
        val theme = if (isDarkTheme) "dark" else "light"
        if (::webView.isInitialized) {
            webView.evaluateJavascript(
                "document.documentElement.setAttribute('data-wb-theme','$theme')",
                null
            )
        }
    }

    // ------------------------------------------------------------------
    // 布局构建
    // ------------------------------------------------------------------

    private fun buildLayout() {
        val bgColor = backgroundColorForTheme()

        rootView = FrameLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(bgColor)
            fitsSystemWindows = false
        }

        webView = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(bgColor)
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = true
            isHorizontalScrollBarEnabled = false
        }

        progressBar = View(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                dpToPx(PROGRESS_BAR_HEIGHT_DP)
            ).apply {
                gravity = Gravity.TOP
            }
            setBackgroundColor(ContextCompat.getColor(this@MainActivity, R.color.wb_accent))
            visibility = View.GONE
            alpha = 1f
            translationX = 0f
        }

        rootView.addView(webView)
        rootView.addView(progressBar)
        setContentView(rootView)
    }

    private fun dpToPx(dp: Int): Int =
        (dp * resources.displayMetrics.density).toInt().coerceAtLeast(1)

    private fun backgroundColorForTheme(): Int =
        ContextCompat.getColor(
            this,
            if (isDarkTheme) R.color.wb_dark_bg else R.color.wb_light_bg
        )

    private fun detectNightMode(): Boolean =
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES

    // ------------------------------------------------------------------
    // WebSettings
    // ------------------------------------------------------------------

    @SuppressLint("SetJavaScriptEnabled", "ObsoleteSdkInt")
    private fun configureWebSettings() {
        val settings: WebSettings = webView.settings

        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true

        settings.allowFileAccess = true
        settings.allowContentAccess = true
        settings.allowFileAccessFromFileURLs = true
        settings.allowUniversalAccessFromFileURLs = true

        settings.mediaPlaybackRequiresUserGesture = false
        settings.cacheMode = WebSettings.LOAD_DEFAULT
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW

        // 视口与缩放：工作台自带 viewport meta，这里不再缩放
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = false
        settings.setSupportZoom(false)
        settings.builtInZoomControls = false
        settings.displayZoomControls = false
        settings.textZoom = 100

        settings.javaScriptCanOpenWindowsAutomatically = false
        settings.setGeolocationEnabled(false)
        settings.defaultTextEncodingName = "utf-8"
        settings.setSupportMultipleWindows(false)

        // API 26+ 强制 HTTPS 会破坏 file:// 下的 JSONP 脚本注入，这里显式放开
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            settings.safeBrowsingEnabled = false
        }
    }

    // ------------------------------------------------------------------
    // WebViewClient：URL 路由 + 错误处理 + 版本注入
    // ------------------------------------------------------------------

    private fun installWebViewClient() {
        webView.webViewClient = object : WebViewClient() {

            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest
            ): Boolean {
                val url = request.url?.toString() ?: return false
                return routeUrl(url)
            }

            @Deprecated("API 24 以下版本才会走这个签名")
            @Suppress("DEPRECATION")
            override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean {
                return routeUrl(url)
            }

            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                super.onPageStarted(view, url, favicon)
                Log.d(TAG, "onPageStarted $url")
            }

            override fun onPageFinished(view: WebView, url: String) {
                super.onPageFinished(view, url)
                Log.d(TAG, "onPageFinished $url")
                injectVersion(view)
            }

            @Deprecated("旧版回调，仅 API 23 以下触发")
            @Suppress("DEPRECATION")
            override fun onReceivedError(
                view: WebView,
                errorCode: Int,
                description: String?,
                failingUrl: String?
            ) {
                Log.d(TAG, "onReceivedError(legacy) code=$errorCode desc=$description url=$failingUrl")
                // 旧签名无法判断是否主框架，仅在主框架 URL 匹配时替换
                if (failingUrl != null && view.url == failingUrl) {
                    showBuiltinErrorPage(description ?: "unknown")
                }
            }

            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: WebResourceError
            ) {
                val desc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    error.description?.toString() ?: ""
                } else {
                    ""
                }
                Log.d(
                    TAG,
                    "onReceivedError url=${request.url} main=${request.isForMainFrame} " +
                            "code=${error.errorCode} desc=$desc"
                )
                if (request.isForMainFrame) {
                    // 主框架失败才展示内置错误页；子资源失败只记录，不打扰用户
                    showBuiltinErrorPage(desc)
                }
            }

            override fun onRenderProcessGone(
                view: WebView,
                detail: RenderProcessGoneDetail
            ): Boolean {
                // 该回调本身只在 API 26+ 触发，但 rendererPriorityAtExit 同样是 26+ 新增，
                // 这里显式判一次版本，保证低版本编译期与运行期都安全
                val priority = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    detail.rendererPriorityAtExit().toString()
                } else {
                    "n/a"
                }
                Log.e(
                    TAG,
                    "onRenderProcessGone didCrash=${detail.didCrash()} priority=$priority"
                )
                Toast.makeText(this@MainActivity, R.string.toast_render_gone, Toast.LENGTH_SHORT)
                    .show()
                return true
            }
        }
    }

    /**
     * @return true 表示由我们接管（不再让 WebView 自己加载）
     */
    private fun routeUrl(rawUrl: String): Boolean {
        val scheme = try {
            Uri.parse(rawUrl).scheme?.lowercase()
        } catch (t: Throwable) {
            Log.e(TAG, "URL 解析失败: $rawUrl", t)
            return false
        }
        return when (scheme) {
            "http", "https" -> {
                openInBrowser(rawUrl)
                true
            }
            "file", null -> false          // file:// 与相对路径留在壳内
            "about" -> false               // about:blank 等留在壳内
            "intent" -> {
                Log.d(TAG, "忽略 intent scheme: $rawUrl")
                true
            }
            else -> {
                Log.d(TAG, "忽略未知 scheme ($scheme): $rawUrl")
                true
            }
        }
    }

    private fun openInBrowser(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: ActivityNotFoundException) {
            Log.e(TAG, "没有可处理该链接的浏览器: $url", e)
            Toast.makeText(this, R.string.toast_no_browser, Toast.LENGTH_SHORT).show()
        } catch (t: Throwable) {
            Log.e(TAG, "打开外部链接失败: $url", t)
        }
    }

    private fun injectVersion(view: WebView) {
        val version = BuildConfig.VERSION_NAME
        val code = JSONObject.quote(version)
        val debug = if (BuildConfig.DEBUG) "true" else "false"
        val js = """
            (function(){
              try {
                window.__APP_VERSION__ = $code;
                window.__APP_VERSION_CODE__ = ${BuildConfig.VERSION_CODE};
                window.__APP_DEBUG__ = $debug;
                window.__BRIDGE_READY__ = !!(window.$BRIDGE_NAME);
                document.documentElement.setAttribute('data-wb-version', $code);
              } catch (e) { console.warn('injectVersion failed', e); }
            })();
        """.trimIndent()
        view.evaluateJavascript(js, null)
    }

    /**
     * 内置错误页：完全内联，不依赖网络与 assets，主框架加载失败时才出现。
     */
    private fun showBuiltinErrorPage(reason: String) {
        val safeReason = reason.replace("<", "&lt;").replace(">", "&gt;")
        val title = getString(R.string.error_page_title)
        val hint = getString(R.string.error_page_hint)
        val retry = getString(R.string.error_page_retry)
        val html = """
            <!DOCTYPE html>
            <html lang="zh-CN">
            <head>
              <meta charset="utf-8">
              <meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
              <title>$title</title>
              <style>
                html,body{margin:0;height:100%;background:#F7F5F0;color:#2b2b2b;
                  font-family:-apple-system,"PingFang SC","Noto Sans CJK SC","Microsoft YaHei",sans-serif;}
                .wrap{display:flex;flex-direction:column;align-items:center;justify-content:center;
                  height:100%;padding:0 32px;text-align:center;box-sizing:border-box;}
                .dot{width:56px;height:56px;border-radius:50%;background:#E8A33D;
                  opacity:.18;margin-bottom:18px;}
                h1{font-size:17px;font-weight:600;margin:0 0 10px;}
                p{font-size:14px;line-height:1.75;color:#6a6a6a;margin:0 0 8px;}
                code{font-size:12px;color:#9a9a9a;word-break:break-all;}
                button{margin-top:22px;border:0;border-radius:12px;padding:11px 26px;
                  font-size:14px;background:#1E2A38;color:#F7F5F0;}
              </style>
            </head>
            <body>
              <div class="wrap">
                <div class="dot"></div>
                <h1>$title</h1>
                <p>$hint</p>
                <code>$safeReason</code>
                <button onclick="location.replace('file:///android_asset/index.html')">$retry</button>
              </div>
            </body>
            </html>
        """.trimIndent()
        webView.loadDataWithBaseURL(
            "file:///android_asset/",
            html,
            "text/html",
            "utf-8",
            null
        )
    }

    // ------------------------------------------------------------------
    // WebChromeClient：日志、进度、单窗口
    // ------------------------------------------------------------------

    private fun installWebChromeClient() {
        webView.webChromeClient = object : WebChromeClient() {

            override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean {
                val level = consoleMessage.messageLevel()?.name ?: "LOG"
                Log.d(
                    TAG,
                    "[console/$level] ${consoleMessage.message()} " +
                            "(${consoleMessage.sourceId()}:${consoleMessage.lineNumber()})"
                )
                return true
            }

            override fun onProgressChanged(view: WebView, newProgress: Int) {
                super.onProgressChanged(view, newProgress)
                updateProgress(newProgress)
            }

            override fun onCreateWindow(
                view: WebView,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message
            ): Boolean {
                // 单窗口策略：工作台所有页面都在同一 WebView 内路由，不需要弹窗
                Log.d(TAG, "onCreateWindow 被拒绝 isDialog=$isDialog gesture=$isUserGesture")
                return false
            }

            override fun onJsAlert(
                view: WebView,
                url: String,
                message: String,
                result: android.webkit.JsResult
            ): Boolean {
                // 交给系统默认对话框
                return super.onJsAlert(view, url, message, result)
            }
        }
    }

    /**
     * 顶部 2dp 进度条：整条宽 = 屏宽，用 translationX 把未完成部分推出左边。
     */
    private fun updateProgress(progress: Int) {
        if (!::progressBar.isInitialized) {
            return
        }
        val p = progress.coerceIn(0, 100)
        val width = if (webView.width > 0) webView.width else resources.displayMetrics.widthPixels
        progressBar.visibility = View.VISIBLE
        progressBar.translationX = -(width.toFloat() * (1f - p / 100f))
        if (p >= 100) {
            progressBar.animate()
                .alpha(0f)
                .setDuration(260L)
                .withEndAction {
                    progressBar.visibility = View.GONE
                    progressBar.alpha = 1f
                    progressBar.translationX = 0f
                }
                .start()
        } else {
            progressBar.animate().cancel()
            progressBar.alpha = 1f
        }
    }

    // ------------------------------------------------------------------
    // 下载
    // ------------------------------------------------------------------

    private fun installDownloadListener() {
        webView.setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            enqueueDownload(url, userAgent, contentDisposition, mimeType)
        }
    }

    private fun enqueueDownload(
        url: String,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?
    ) {
        try {
            val fileName = URLUtil.guessFileName(url, contentDisposition, mimeType)
            val request = DownloadManager.Request(Uri.parse(url)).apply {
                setTitle(fileName)
                setDescription(getString(R.string.app_name))
                setMimeType(mimeType)
                setNotificationVisibility(
                    DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                )
                setAllowedOverMetered(true)
                setAllowedOverRoaming(true)
                addRequestHeader("User-Agent", userAgent ?: "")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
                } else {
                    // API 24-28 依赖 manifest 里 maxSdkVersion=28 的写权限
                    setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
                }
            }
            val manager = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            manager.enqueue(request)
            Toast.makeText(this, R.string.toast_download_started, Toast.LENGTH_SHORT).show()
            Log.d(TAG, "下载已入队 file=$fileName url=$url")
        } catch (e: SecurityException) {
            Log.e(TAG, "下载被权限拒绝 url=$url", e)
            fallbackDownloadToAppDir(url, contentDisposition, mimeType)
        } catch (t: Throwable) {
            Log.e(TAG, "下载启动失败 url=$url", t)
            Toast.makeText(this, R.string.toast_download_failed, Toast.LENGTH_SHORT).show()
        }
    }

    /** 公共下载目录不可写时退到应用私有 Downloads 目录 */
    private fun fallbackDownloadToAppDir(
        url: String,
        contentDisposition: String?,
        mimeType: String?
    ) {
        try {
            val fileName = URLUtil.guessFileName(url, contentDisposition, mimeType)
            val request = DownloadManager.Request(Uri.parse(url)).apply {
                setTitle(fileName)
                setMimeType(mimeType)
                setNotificationVisibility(
                    DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                )
                setDestinationInExternalFilesDir(
                    this@MainActivity,
                    Environment.DIRECTORY_DOWNLOADS,
                    fileName
                )
            }
            (getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).enqueue(request)
            Toast.makeText(this, R.string.toast_download_started, Toast.LENGTH_SHORT).show()
        } catch (t: Throwable) {
            Log.e(TAG, "私有目录下载也失败", t)
            Toast.makeText(this, R.string.toast_download_failed, Toast.LENGTH_SHORT).show()
        }
    }

    // ------------------------------------------------------------------
    // 返回键：优先回 WebView 历史，否则双击退出
    // ------------------------------------------------------------------

    private fun installBackHandler() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (::webView.isInitialized && webView.canGoBack()) {
                    webView.goBack()
                    return
                }
                val now = System.currentTimeMillis()
                if (now - lastBackPressedAt <= EXIT_WINDOW_MS) {
                    finish()
                } else {
                    lastBackPressedAt = now
                    Toast.makeText(
                        this@MainActivity,
                        R.string.toast_exit_hint,
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        })
    }

    // ------------------------------------------------------------------
    // 系统栏外观与 insets
    // ------------------------------------------------------------------

    @Suppress("DEPRECATION")
    private fun applySystemBarAppearance() {
        val bg = backgroundColorForTheme()
        isDarkTheme = detectNightMode()

        // 透明系统栏，颜色交给 rootView 背景
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }

        if (::rootView.isInitialized) {
            rootView.setBackgroundColor(bg)
        }
        if (::webView.isInitialized) {
            webView.setBackgroundColor(bg)
        }

        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.isAppearanceLightStatusBars = !isDarkTheme
        controller.isAppearanceLightNavigationBars = !isDarkTheme
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    private fun installWindowInsetsHandler() {
        ViewCompat.setOnApplyWindowInsetsListener(rootView) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or
                        WindowInsetsCompat.Type.displayCutout()
            )
            // WebView 内容避开状态栏/导航栏/挖孔
            webView.setPadding(bars.left, bars.top, bars.right, bars.bottom)

            // 进度条贴在状态栏下方
            val lp = progressBar.layoutParams as FrameLayout.LayoutParams
            lp.topMargin = bars.top
            lp.leftMargin = bars.left
            lp.rightMargin = bars.right
            progressBar.layoutParams = lp

            insets
        }
        ViewCompat.requestApplyInsets(rootView)
    }

    // ------------------------------------------------------------------
    // 供 WebBridge 调用
    // ------------------------------------------------------------------

    /** 由 WebBridge.pickFile() 调用，弹出系统文件选择器（text/*） */
    fun requestFilePick() {
        try {
            filePickerLauncher.launch(arrayOf("text/*", "application/json", "text/csv"))
        } catch (t: Throwable) {
            Log.e(TAG, "打开文件选择器失败", t)
        }
    }

    /** 供 WebBridge 在 JS 线程回调里安全执行 JS */
    fun runJs(script: String) {
        if (!::webView.isInitialized) {
            return
        }
        runOnUiThread {
            try {
                webView.evaluateJavascript(script, null)
            } catch (t: Throwable) {
                Log.e(TAG, "runJs 失败", t)
            }
        }
    }
}