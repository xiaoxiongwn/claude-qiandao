package com.checkin.app.web

/** WebView 和后台任务共用同一个 UA。
 *  Cloudflare 的 cf_clearance 绑定 UA：验证时用什么 UA，之后请求就要用同一个。
 *
 *  这是旧版一直在用的 Chrome 手机 UA，已知能过 panel.freecloud.ltd 的 Cloudflare 验证。
 *  上一版我改成“系统 WebView 默认 UA 去掉 ; wv”，结果没去干净：里面还有
 *  "Version/4.0" 和 "Build/xxxx"，这两个都是 WebView 才有的标记，
 *  Cloudflare 一看就知道不是真 Chrome，验证页就一直循环。 */
object UserAgents {
    const val CHROME_MOBILE =
        "Mozilla/5.0 (Linux; Android 14; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/126.0.0.0 Mobile Safari/537.36"
}
