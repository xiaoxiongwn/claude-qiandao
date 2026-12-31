package com.checkin.app.ui

import android.annotation.SuppressLint
import android.os.Message
import android.webkit.*
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.checkin.app.data.CheckinLog
import com.checkin.app.data.Site
import com.checkin.app.web.AdBlocker
import com.checkin.app.web.AutoCheckinJs
import com.checkin.app.web.ClickRunner
import com.checkin.app.web.ClickSteps
import com.checkin.app.web.LoginReset
import com.checkin.app.web.PageInspectJs
import com.checkin.app.web.PageRescueJs
import com.checkin.app.web.TelegramLoginJs
import com.checkin.app.web.UserAgents
import com.checkin.app.web.ProxyHelper
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** WebView 页：打开站点的首页（登录）或签到页（自动签到）。
 *  auto=true 时，页面加载完注入 JS 自动点签到按钮，2 秒后按成功关键词判定，
 *  回调 onResult(success, message)。登录成功后把 Cookie 快照回传 onCookieSaved，
 *  供后台 HTTP 签到用。 */
@OptIn(ExperimentalLayoutApi::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebViewScreen(
    site: Site,
    auto: Boolean,
    onResult: (Boolean, String) -> Unit,
    onCookieSaved: (String) -> Unit,
    onClose: () -> Unit,
    onBlockAdsChanged: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    var status by remember {
        mutableStateOf(
            if (site.hasProxy() && site.proxyType == "SOCKS5")
                "注意：WebView 不支持 SOCKS5，这个站前台打开可能打不开，后台 HTTP 签到会走 SOCKS5"
            else if (auto) "正在打开签到页…" else "请先登录该网站"
        )
    }
    var webView by remember { mutableStateOf<WebView?>(null) }
    // Cloudflare 验证、续期确认这类小页面：网站用 window.open 弹出来的，
    // 之前没接 onCreateWindow，所以根本不出现。现在接到 popupWebView 里单独显示。
    var popupWebView by remember { mutableStateOf<WebView?>(null) }
    // 屏蔽开关：AtomicBoolean 给后台线程的拦截器读，Ui 状态给开关显示，
    // 两边一起改，改完立即刷新页面生效，并存进数据库。
    val blockAdsOn = remember { java.util.concurrent.atomic.AtomicBoolean(site.blockAds) }
    var blockAdsUi by remember { mutableStateOf(site.blockAds) }
    fun setBlockAds(v: Boolean) {
        blockAdsOn.set(v); blockAdsUi = v; onBlockAdsChanged(v)
        webView?.reload()
    }
    var finished by remember { mutableStateOf(false) }
    // 结果条可以手动关掉，关掉后网页能用满整个屏幕。
    var showResult by remember { mutableStateOf(true) }
    // 多步点击（“A > B”）的执行器：每个页面一个。
    val clickRunner = remember { ClickRunner() }
    // 诊断记录：被拦截的请求、加载失败、JS 报错、弹窗事件。续期灰屏时点底部“诊断”查看。
    // 只记不带参数的网址（去掉 ? 后面的部分），避免把登录令牌记下来。
    val diag = remember { java.util.concurrent.ConcurrentLinkedQueue<String>() }
    fun logDiag(msg: String) { diag.add(msg); while (diag.size > 140) diag.poll() }
    fun shortUrl(u: Any?): String = u.toString().substringBefore("?").take(160)
    var showDiag by remember { mutableStateOf(false) }
    var showReset by remember { mutableStateOf(false) }
    // 手机屏幕小：全屏隐藏顶部栏和系统栏，网页用满整个屏幕；
    // 桌面视图把页面缩成桌面宽度，一屏装下更多，弹窗不会掉到屏幕下面去。
    var fullscreen by remember { mutableStateOf(false) }
    var wideUi by remember { mutableStateOf(false) }
    val wideOn = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    var menuOpen by remember { mutableStateOf(false) }
    val siteHost = remember(site.homeUrl) {
        try { java.net.URI(site.homeUrl).host?.removePrefix("www.") } catch (e: Exception) { null }
    }
    var resultOk by remember { mutableStateOf(false) }
    var resultMsg by remember { mutableStateOf("") }
    val url = if (auto) site.checkinUrl.ifBlank { site.homeUrl } else site.homeUrl
    val proxyNote = if (site.hasProxy()) " · 代理：${site.proxyLabel()}" else ""

    // 系统返回键：先关小页面，再回首页，不用退出 App 再进来。
    BackHandler(onBack = {
        if (popupWebView != null) popupWebView = null
        else if (fullscreen) fullscreen = false
        else onClose()
    })

    // 全屏时隐藏状态栏和导航栏（上滑边缘可临时呼出）；离开页面一定要恢复。
    val localCtx = androidx.compose.ui.platform.LocalContext.current
    val activity = localCtx as? android.app.Activity
    // 自动点 Telegram 登录按钮：开关 + 每次打开页面最多自动点 2 次，防止登录失败时一直循环。
    var tgUi by remember { mutableStateOf(TelegramLoginJs.isEnabled(localCtx)) }
    val tgOn = remember { java.util.concurrent.atomic.AtomicBoolean(TelegramLoginJs.isEnabled(localCtx)) }
    val tgAttempts = remember { java.util.concurrent.atomic.AtomicInteger(0) }
    val tgPolling = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    LaunchedEffect(fullscreen) {
        val w = activity?.window ?: return@LaunchedEffect
        val c = androidx.core.view.WindowCompat.getInsetsController(w, w.decorView)
        if (fullscreen) {
            c.systemBarsBehavior =
                androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            c.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        } else {
            c.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            activity?.window?.let { w ->
                androidx.core.view.WindowCompat.getInsetsController(w, w.decorView)
                    .show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    // 关页面时把 Cookie 写到磁盘，否则登录态只在内存里，杀掉 App 就没了。
    DisposableEffect(Unit) {
        onDispose { CookieManager.getInstance().flush() }
    }

    fun rescue() {
        webView?.evaluateJavascript(PageRescueJs.rescue()) { r ->
            logDiag("找弹窗：" + (r ?: "").take(400))
            status = "已尝试把弹窗拉进屏幕，没看到就点“工具 → 缩小视图”"
        }
    }
    fun inspectPage() {
        webView?.evaluateJavascript(PageRescueJs.inspect()) { r ->
            val txt = (r ?: "").removeSurrounding("\"")
                .replace("\\n", "\n").replace("\\\"", "\"").replace("\\\\", "\\")
            txt.lines().forEach { logDiag("检查：" + it.take(300)) }
            showDiag = true
        }
    }
    // 页面空白时用：看内容有没有渲染出来、哪一层高度是 0 或被裁掉。
    fun inspectLayout() {
        webView?.evaluateJavascript(PageInspectJs.layout()) { r ->
            val txt = (r ?: "").removeSurrounding("\"")
                .replace("\\n", "\n").replace("\\\"", "\"").replace("\\\\", "\\")
            txt.lines().forEach { logDiag("页面结构：" + it.take(300)) }
            showDiag = true
        }
    }
    // 清除登录之后：把数据库里保存的 Cookie 快照也更新掉（不然后台签到还在用旧账号的），
    // 重置“已点过”的状态，再重新打开首页。
    fun afterReset(msg: String) {
        showReset = false
        tgAttempts.set(0)
        clickRunner.reset()
        onCookieSaved(android.webkit.CookieManager.getInstance().getCookie(site.homeUrl) ?: "")
        logDiag(msg)
        status = msg
        webView?.loadUrl(site.homeUrl)
    }
    // 找只有图标的按钮的选择器：列出看得见的按钮/链接。
    fun listButtons() {
        webView?.evaluateJavascript(PageInspectJs.buttons()) { r ->
            val txt = (r ?: "").removeSurrounding("\"")
                .replace("\\n", "\n").replace("\\\"", "\"").replace("\\\\", "\\")
            txt.lines().forEach { logDiag("按钮：" + it.take(300)) }
            showDiag = true
        }
    }
    fun openInSystemBrowser() {
        val u = webView?.url ?: site.homeUrl
        try {
            activity?.startActivity(
                android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(u))
            )
        } catch (e: Exception) {
            status = "没有可用的系统浏览器"
        }
    }
    fun setWide(v: Boolean) {
        wideOn.set(v); wideUi = v
        if (v) webView?.evaluateJavascript(PageRescueJs.wideViewport(1024), null)
        else webView?.reload()
    }

    // 工具菜单：下拉层，不占页面高度。
    @Composable
    fun ToolsButton() {
        Box {
            OutlinedButton(
                onClick = { menuOpen = true },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp)
            ) { Text("工具 ▾") }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = { Text("找弹窗（把看不到的弹窗拉进屏幕）") },
                    onClick = { menuOpen = false; rescue() }
                )
                DropdownMenuItem(
                    text = { Text("检查弹窗结构（弹窗只剩一条线时用，再发我）") },
                    onClick = { menuOpen = false; inspectPage() }
                )
                DropdownMenuItem(
                    text = { Text("检查页面结构（页面一片空白时用，再发我）") },
                    onClick = { menuOpen = false; inspectLayout() }
                )
                DropdownMenuItem(
                    text = { Text("列出页面上的按钮（找图标按钮的选择器用）") },
                    onClick = { menuOpen = false; listButtons() }
                )
                DropdownMenuItem(
                    text = { Text("用系统浏览器打开当前页") },
                    onClick = { menuOpen = false; openInSystemBrowser() }
                )
                DropdownMenuItem(
                    text = { Text(if (wideUi) "恢复正常视图" else "缩小视图（整页缩小，一屏看更多）") },
                    onClick = { menuOpen = false; setWide(!wideUi) }
                )
                DropdownMenuItem(
                    text = { Text(if (fullscreen) "退出全屏" else "全屏（隐藏顶部栏和系统栏）") },
                    onClick = { menuOpen = false; fullscreen = !fullscreen }
                )
                DropdownMenuItem(
                    text = { Text("手动点签到") },
                    onClick = {
                        menuOpen = false
                        val v = webView
                        if (v != null && ClickSteps.isMulti(site.buttonText, site.buttonSelector)) {
                            // 多步：按顺序点，每步等按钮出现；只点，不回报成功/失败。
                            if (clickRunner.isRunning()) {
                                status = "多步点击正在进行中…"
                            } else {
                                clickRunner.reset()
                                clickRunner.start(
                                    v, scope, site.buttonText, site.buttonSelector, site.successKeyword,
                                    report = false, onStatus = { status = it }, onResult = { _, _ -> }
                                )
                            }
                        } else {
                            v?.evaluateJavascript(
                                AutoCheckinJs.clickScript(site.buttonText, site.buttonSelector), null
                            )
                        }
                    }
                )
                DropdownMenuItem(
                    text = { Text(if (blockAdsUi) "屏蔽广告：开（点此关闭）" else "屏蔽广告：关（点此开启）") },
                    onClick = { menuOpen = false; setBlockAds(!blockAdsUi) }
                )
                DropdownMenuItem(
                    text = { Text(if (tgUi) "自动点 Telegram 登录按钮：开（点此关闭）" else "自动点 Telegram 登录按钮：关（点此开启）") },
                    onClick = {
                        menuOpen = false
                        tgUi = !tgUi
                        tgOn.set(tgUi)
                        TelegramLoginJs.setEnabled(localCtx, tgUi)
                    }
                )
                DropdownMenuItem(
                    text = { Text("切换账号 / 清除登录…") },
                    onClick = { menuOpen = false; showReset = true }
                )
                DropdownMenuItem(text = { Text("刷新") }, onClick = { menuOpen = false; webView?.reload() })
                DropdownMenuItem(text = { Text("诊断") }, onClick = { menuOpen = false; showDiag = true })
                DropdownMenuItem(text = { Text("返回首页") }, onClick = { menuOpen = false; onClose() })
            }
        }
    }

    fun handleResult(ok: Boolean, msg: String) {
        resultOk = ok; resultMsg = msg; finished = true; showResult = true
        onResult(ok, msg)
    }

    Box(modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize()) {
        // 一条紧凑的顶栏：返回、站名和状态（各一行）、工具菜单。
        // 原来的标题行、状态行、广告开关行、底部按钮行合起来要占掉四分之一屏，
        // 手机上留给网页的高度太小，弹窗就排到屏幕外面去了。
        if (!fullscreen) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
            ) {
                TextButton(onClick = onClose, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("←") }
                Column(Modifier.weight(1f)) {
                    Text(site.name, style = MaterialTheme.typography.titleSmall, maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    Text(status + proxyNote, style = MaterialTheme.typography.bodySmall, maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }
                ToolsButton()
            }
        }
        // 签到出结果后在页面上方显示一条窄条，右侧“关闭”可以收起来，
        // 不再占用一大块网页空间。
        if (finished && showResult && !fullscreen) {
            Row(
                Modifier.fillMaxWidth()
                    .background(
                        if (resultOk) androidx.compose.ui.graphics.Color(0xFFE8F5E9)
                        else androidx.compose.ui.graphics.Color(0xFFFCE8E8)
                    )
                    .padding(horizontal = 12.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
            ) {
                Text(
                    (if (resultOk) "✅ 签到成功" else "❌ 签到失败") + "  " + resultMsg,
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2
                )
                TextButton(onClick = onClose) { Text("返回首页") }
                TextButton(onClick = { showResult = false }) { Text("关闭") }
            }
        }
        AndroidView(
            modifier = Modifier.weight(1f),
            factory = { ctx ->
                WebView(ctx).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.databaseEnabled = true
                    settings.cacheMode = WebSettings.LOAD_DEFAULT
                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                    settings.loadWithOverviewMode = true
                    settings.useWideViewPort = true
                    // 允许双指缩放（隐藏系统自带的 +/- 按钮），验证框太小时可以放大再点。
                    settings.setSupportZoom(true)
                    settings.builtInZoomControls = true
                    settings.displayZoomControls = false
                    // 弹窗支持：没有这两行，window.open 出来的验证小页面永远不会出现。
                    settings.setSupportMultipleWindows(true)
                    settings.javaScriptCanOpenWindowsAutomatically = true
                    // 去掉 WebView 标志里的 "wv"，用普通手机 Chrome 的 UA，
                    // 有些站（包括 Cloudflare）对 WebView 会更严、更容易弹验证。
                    // 用旧版一直在用的 Chrome 手机 UA（见 UserAgents.kt）。
                    // 上一版改成“系统默认 UA 去掉 wv”后，Cloudflare 验证页会循环。
                    settings.userAgentString = UserAgents.CHROME_MOBILE
                    // 登录记不住的常见原因之一：第三方 Cookie 被禁，
                    // 有的站登录要经过另一个域名，不开就登不上、也留不住。
                    CookieManager.getInstance().setAcceptCookie(true)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    webChromeClient = object : WebChromeClient() {
                        override fun onCreateWindow(
                            view: WebView, isDialog: Boolean, isUserGesture: Boolean,
                            resultMsg: Message
                        ): Boolean {
                            val popup = WebView(view.context).apply {
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.databaseEnabled = true
                                settings.setSupportMultipleWindows(true)
                                settings.javaScriptCanOpenWindowsAutomatically = true
                                settings.userAgentString = view.settings.userAgentString
                                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                                webViewClient = object : WebViewClient() {
                                    // 只在“从别的域（如 oauth.telegram.org）跳回本站”时，才关小页面、
                                    // 让主页面接手（hax 的 Telegram 登录就是这样）。
                                    // 小页面一开始就是本站网址（如 bot-hosting.net 的续期验证）时
                                    // 绝对不能关：旧代码一律关，小页面刚出现就被关掉，
                                    // 主页面等不到验证结果，就只剩一层灰。
                                    override fun shouldOverrideUrlLoading(
                                        v: WebView, request: WebResourceRequest
                                    ): Boolean {
                                        logDiag("弹窗跳转 " + shortUrl(request.url))
                                        val host = request.url.host ?: return false
                                        val base = siteHost ?: return false
                                        val fromHost = try {
                                            java.net.URI(v.url ?: "").host
                                        } catch (e: Exception) { null }
                                        val fromOutside = fromHost != null &&
                                            !(fromHost == base || fromHost.endsWith(".$base"))
                                        val toSite = host == base || host.endsWith(".$base")
                                        if (fromOutside && toSite) {
                                            popupWebView = null
                                            webView?.loadUrl(request.url.toString())
                                            return true
                                        }
                                        return false
                                    }
                                    override fun onReceivedError(
                                        v: WebView, request: WebResourceRequest, error: WebResourceError
                                    ) {
                                        logDiag("弹窗加载失败 " + shortUrl(request.url) + " " + error.description)
                                    }
                                    override fun onPageFinished(v: WebView, url: String?) {
                                        super.onPageFinished(v, url)
                                        CookieManager.getInstance().flush()
                                        CookieManager.getInstance().getCookie(site.homeUrl)
                                            ?.let { onCookieSaved(it) }
                                        status = "验证小页面已打开，请在里面完成验证"
                                    }
                                }
                                webChromeClient = object : WebChromeClient() {
                                    override fun onCloseWindow(window: WebView) {
                                        logDiag("弹窗被网页关闭")
                                        popupWebView = null
                                    }
                                    override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                                        if (m.messageLevel() == ConsoleMessage.MessageLevel.ERROR)
                                            logDiag("弹窗JS报错 " + m.message().take(120))
                                        return false
                                    }
                                }
                            }
                            logDiag("网页用 window.open 打开了弹窗")
                            popupWebView = popup
                            (resultMsg.obj as WebView.WebViewTransport).webView = popup
                            resultMsg.sendToTarget()
                            return true
                        }
                        override fun onCloseWindow(window: WebView) {
                            popupWebView = null
                        }
                        override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                            if (m.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                                logDiag("JS报错 " + m.message().take(120))
                                // 网站按需加载的脚本块没下载下来（连接中途断了），弹窗之类的功能
                                // 就会缺零件：灰屏、点了没反应。直接提示，别让人干等。
                                if (m.message().contains("dynamically imported module")) {
                                    status = "页面脚本没加载全（网络连接中断），请点 工具→刷新，等页面完整加载后再点续期"
                                }
                            }
                            return false
                        }
                    }
                    webViewClient = object : WebViewClient() {
                        // 广告屏蔽：在后台线程拦截广告请求，返回空内容。
                        override fun shouldInterceptRequest(
                            view: WebView, request: WebResourceRequest
                        ): WebResourceResponse? {
                            if (blockAdsOn.get() && AdBlocker.shouldBlock(request, siteHost)) {
                                logDiag("已拦截 " + shortUrl(request.url))
                                return AdBlocker.blockedResponse(request.url.toString())
                            }
                            return super.shouldInterceptRequest(view, request)
                        }
                        override fun onReceivedError(
                            view: WebView, request: WebResourceRequest, error: WebResourceError
                        ) {
                            logDiag("加载失败 " + shortUrl(request.url) + " " + error.description)
                        }
                        override fun onReceivedHttpError(
                            view: WebView, request: WebResourceRequest, resp: WebResourceResponse
                        ) {
                            if (resp.statusCode >= 400)
                                logDiag("HTTP ${resp.statusCode} " + shortUrl(request.url))
                        }
                        // 代理需要账号密码时自动回填；不是代理的认证不要在这里填。
                        override fun onReceivedHttpAuthRequest(
                            view: WebView, handler: HttpAuthHandler, host: String, realm: String
                        ) {
                            if (site.hasProxy() && site.proxyUser.isNotBlank()
                                && host == site.proxyHost
                            ) handler.proceed(site.proxyUser, site.proxyPass)
                            else super.onReceivedHttpAuthRequest(view, handler, host, realm)
                        }
                        override fun onPageFinished(view: WebView, url: String?) {
                            super.onPageFinished(view, url)
                            // 存一份 Cookie 快照，供后台 HTTP 用；写盘，否则只在内存里。
                            CookieManager.getInstance().flush()
                            // 首页和签到页可能在不同子域，两个都取，合起来存，
                            // 只取首页会丢签到页的登录 Cookie。
                            val cookies = listOfNotNull(
                                CookieManager.getInstance().getCookie(site.homeUrl),
                                site.checkinUrl.ifBlank { null }
                                    ?.let { CookieManager.getInstance().getCookie(it) }
                            ).flatMap { it.split(";").map { c -> c.trim() } }
                                .distinct().joinToString("; ")
                            if (cookies.isNotBlank()) onCookieSaved(cookies)
                            // Cloudflare 整页验证（“请稍候… / Just a moment”）期间不往页面里注入任何脚本：
                            // 它会检查页面有没有被改动，动了容易一直验证不过。
                            val t = view.title ?: ""
                            val onCfChallenge = t.contains("Just a moment", true) ||
                                t.contains("请稍候") || t.contains("Attention Required", true) ||
                                (url ?: "").contains("__cf_chl")
                            if (!onCfChallenge) {
                                // 屏蔽广告：把页面里常见的广告容器藏起来。
                                if (blockAdsOn.get()) view.evaluateJavascript(AdBlocker.hideAdsJs(), null)
                                // 弹窗/验证框掉到屏幕外时自动拉回来；桌面视图每次翻页后重新套用。
                                if (wideOn.get()) view.evaluateJavascript(PageRescueJs.wideViewport(1024), null)
                                view.evaluateJavascript(PageRescueJs.watcher(), null)
                                // 登录页上有 Telegram 登录按钮（说明没登录）：按钮可能要等脚本加载，
                                // 或者要先点开菜单里的 Login 才出现，所以最多轮询约 20 秒，出现后替你点一下。
                                if (tgOn.get() && tgAttempts.get() < 2 && tgPolling.compareAndSet(false, true)) {
                                    scope.launch {
                                        try {
                                            var tries = 0
                                            while (tries < 14) {
                                                delay(1500)
                                                tries++
                                                val r = ClickSteps.eval(view, TelegramLoginJs.locate()) ?: continue
                                                val p = r.trim('"').split(",").mapNotNull { it.toDoubleOrNull() }
                                                if (p.size < 5 || p[2] <= 0.0) continue
                                                val f = view.width / p[2]
                                                val x = ((p[0] - p[3]) * f).toFloat()
                                                val y = ((p[1] - p[4]) * f).toFloat()
                                                if (x < 0f || y < 0f || x > view.width || y > view.height) {
                                                    logDiag("Telegram 登录按钮在屏幕外，没有自动点")
                                                    break
                                                }
                                                tgAttempts.incrementAndGet()
                                                logDiag("自动点 Telegram 登录按钮（${x.toInt()},${y.toInt()}）")
                                                TelegramLoginJs.tap(view, x, y)
                                                break
                                            }
                                        } finally {
                                            tgPolling.set(false)
                                        }
                                    }
                                }
                            }
                            if (!auto) { status = "已打开，请手动登录"; return }
                            // 多步点击（按钮文字里有 > ）：交给 ClickRunner 逐步点。
                            // Cloudflare 整页验证页上不点；翻页会再次进到这里，运行中/已完成时会被忽略。
                            if (ClickSteps.isMulti(site.buttonText, site.buttonSelector)) {
                                if (!onCfChallenge) {
                                    clickRunner.start(
                                        view, scope, site.buttonText, site.buttonSelector, site.successKeyword,
                                        report = true,
                                        onStatus = { status = it },
                                        onResult = { ok, msg -> handleResult(ok, msg) }
                                    )
                                }
                                return
                            }
                            scope.launch {
                                delay(1500)
                                view.evaluateJavascript(AutoCheckinJs.clickScript(site.buttonText, site.buttonSelector)) { r ->
                                    if (r?.contains("not_found") == true) {
                                        status = "未找到签到按钮（文字“${site.buttonText}”）"
                                        handleResult(false, "按钮未找到：请检查按钮文字/选择器，或手动点")
                                    } else {
                                        status = "已点击签到，正在确认结果…"
                                        // evaluateJavascript 的回调不是协程，delay 必须再包一层 launch。
                                        scope.launch {
                                            delay(2000)
                                            view.evaluateJavascript(AutoCheckinJs.successCheckScript(site.successKeyword)) { r2 ->
                                                val ok = r2?.contains("success") == true
                                                status = if (ok) "签到成功" else "点了，但没看到“${site.successKeyword}”"
                                                handleResult(ok, if (ok) "成功：出现“${site.successKeyword}”" else "已点击，未确认成功，请看页面")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    // 先切代理（WebView 代理是 App 全局的，切站时先改再加载），
                    // 再加载页面；代理切换是异步的，等 300ms 更稳。
                    ProxyHelper.applyToWebView(site)
                    postDelayed({ loadUrl(url) }, 300)
                    webView = this
                }
            }
        )
    }

    // 全屏时顶栏隐藏，只留一个半透明的小“工具”按钮在右上角。
    if (fullscreen) {
        Box(
            Modifier.align(androidx.compose.ui.Alignment.TopEnd).padding(4.dp)
                .background(
                    MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                    androidx.compose.foundation.shape.RoundedCornerShape(8.dp)
                )
        ) { ToolsButton() }
    }

    // Cloudflare 验证小页面：盖在主页面上面（不再用系统 Dialog，Dialog 会在后面铺一层
    // 灰色遮罩，小页面里的 WebView 有的机型还画不出来，看起来就是“只变灰”）。
    // 验证完点“完成”只收起小页面，绝不刷新主页面：主页面在等小页面的验证结果，
    // 一刷新这次续期流程就丢了，要回主页面再点一次“续期”。
    if (popupWebView != null) {
        Column(
            Modifier.fillMaxSize()
                .background(MaterialTheme.colorScheme.surface)
                .pointerInput(Unit) { detectTapGestures { } }
                .padding(8.dp)
        ) {
            Row(
                Modifier.fillMaxWidth().padding(8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
            ) {
                Text("验证小页面", style = MaterialTheme.typography.titleMedium)
                Button(onClick = { popupWebView = null }) { Text("完成，回到主页面") }
            }
            Text(
                "请在下面完成 Cloudflare 验证。验证通过后小页面一般会自己关闭；没关就点右上角“完成”，再点一次页面里的“续期”。",
                Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodySmall
            )
            popupWebView?.let { popup ->
                AndroidView(modifier = Modifier.weight(1f).fillMaxWidth(), factory = { popup })
            }
        }
    }
    } // Box

    if (showReset) {
        AlertDialog(
            onDismissRequest = { showReset = false },
            title = { Text("切换账号 / 清除登录") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("清除后要重新登录。按你想换的东西选一种：",
                        Modifier.padding(bottom = 8.dp), style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = {
                        val n = LoginReset.clearSite(site, keepCloudflare = true)
                        afterReset("已清除本站登录（$n 项，保留 Cloudflare 验证）")
                    }) { Text("只清除本站登录") }
                    Text("相当于在网站上退出登录。但用 Telegram/Discord 登录的站，它们那边还记着你，再点登录会直接用回原来的账号。",
                        Modifier.padding(bottom = 12.dp), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = {
                        val n = LoginReset.clearSite(site, keepCloudflare = true) + LoginReset.clearTelegram()
                        afterReset("已清除本站和 Telegram 登录（$n 项）")
                    }) { Text("清除本站 + Telegram 登录") }
                    Text("换 Telegram 账号用：蓝色按钮不会再显示原来的账号，登录时要输入手机号。",
                        Modifier.padding(bottom = 12.dp), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = {
                        LoginReset.clearEverything()
                        afterReset("已清除所有网站的 Cookie 和本地存储")
                    }) { Text("清除所有网站数据") }
                    Text("所有网站的 Cookie 和本地存储全部清空，包括 Discord 的登录和 Cloudflare 验证，所有站都要重新登录。换 Discord 账号要用这一项。",
                        style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { showReset = false }) { Text("取消") } }
        )
    }

    if (showDiag) {
        // 第一行写明环境：系统 WebView 版本太旧时，新网站的弹窗样式可能整个渲染不出来。
        val wp = if (android.os.Build.VERSION.SDK_INT >= 26) android.webkit.WebView.getCurrentWebViewPackage() else null
        val env = "环境：WebView ${wp?.packageName ?: "?"} ${wp?.versionName ?: "?"}；" +
            "Android ${android.os.Build.VERSION.RELEASE}；${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}"
        val text = env + "\n" + diag.joinToString("\n").ifBlank { "暂无记录。先在页面里点一次“续期”，再回来看。" }
        val clipboard = LocalClipboardManager.current
        AlertDialog(
            onDismissRequest = { showDiag = false },
            title = { Text("诊断记录") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(text, style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(onClick = { clipboard.setText(AnnotatedString(text)) }) { Text("复制") }
            },
            dismissButton = { TextButton(onClick = { showDiag = false }) { Text("关闭") } }
        )
    }
}

@Composable
fun LogScreen(logs: List<CheckinLog>) {
    LazyColumn(Modifier.fillMaxSize().padding(12.dp)) {
        if (logs.isEmpty()) item { Text("暂无签到记录。定时跑完后这里会有结果。") }
        items(logs) { log ->
            Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Column(Modifier.padding(12.dp)) {
                    Text("${if (log.success) "✅ 成功" else "❌ 失败"}  ${log.siteName}  · ${log.mode}")
                    Text(log.message, style = MaterialTheme.typography.bodySmall)
                    Text(
                        java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault())
                            .format(java.util.Date(log.time)),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
    }
}
