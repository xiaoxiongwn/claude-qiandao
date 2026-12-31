package com.checkin.app.web

import android.webkit.CookieManager
import android.webkit.WebStorage
import com.checkin.app.data.Site

/** 切换账号 / 清除登录。
 *  WebView 里没有“清除某个网站数据”的现成接口，这里按 Cookie 名逐个让它过期。
 *  注意各家登录状态存在哪儿：
 *   - 网站自己的登录：Cookie（session_token 之类），可以按站点清；
 *   - Telegram 登录组件（“Log in as …”）：oauth.telegram.org 的 Cookie，可以清；
 *   - Discord：登录令牌存在页面的本地存储里，不在 Cookie 里，清 Cookie 清不掉，
 *     只能清“所有网站数据”（或者在 Discord 页面里自己退出登录）。 */
object LoginReset {
    private val TELEGRAM_URLS = listOf(
        "https://oauth.telegram.org", "https://web.telegram.org", "https://telegram.org"
    )

    /** Cloudflare 的通行证类 Cookie：清登录时默认保留，不然下次又要重新过人机验证。 */
    private fun isCloudflare(name: String): Boolean {
        val n = name.lowercase()
        return n.startsWith("cf_") || n.startsWith("__cf") || n.startsWith("_cf")
    }

    private fun names(cookie: String?): List<String> =
        cookie?.split(";")?.map { it.substringBefore("=").trim() }?.filter { it.isNotEmpty() } ?: emptyList()

    /** 让 url 对应的 Cookie 过期。同名 Cookie 可能是“仅本域”也可能是“Domain=.父域”，两种写法都发。 */
    private fun expireAll(url: String, keepCloudflare: Boolean): Int {
        val cm = CookieManager.getInstance()
        val host = try { java.net.URI(url).host } catch (e: Exception) { null } ?: return 0
        val parent = host.split(".").takeLast(2).joinToString(".")
        var count = 0
        for (name in names(cm.getCookie(url))) {
            if (keepCloudflare && isCloudflare(name)) continue
            cm.setCookie(url, "$name=; Max-Age=0; Path=/")
            cm.setCookie(url, "$name=; Max-Age=0; Path=/; Domain=$host")
            cm.setCookie(url, "$name=; Max-Age=0; Path=/; Domain=.$parent")
            count++
        }
        return count
    }

    /** 只清这个站（首页域名 + 签到页域名）的登录，默认保留 Cloudflare 通行证。返回清掉的 Cookie 个数。 */
    fun clearSite(site: Site, keepCloudflare: Boolean = true): Int {
        val urls = listOfNotNull(site.homeUrl, site.checkinUrl.ifBlank { null }).distinct()
        var n = 0
        for (u in urls) n += expireAll(u, keepCloudflare)
        CookieManager.getInstance().flush()
        return n
    }

    /** 清 Telegram 登录组件的登录状态（换 Telegram 账号用）。 */
    fun clearTelegram(): Int {
        var n = 0
        for (u in TELEGRAM_URLS) n += expireAll(u, false)
        CookieManager.getInstance().flush()
        return n
    }

    /** 清掉所有网站的 Cookie 和本地存储（等于浏览器里的“清除浏览数据”）。所有站都要重新登录。 */
    fun clearEverything() {
        val cm = CookieManager.getInstance()
        cm.removeAllCookies(null)
        cm.flush()
        WebStorage.getInstance().deleteAllData()
    }
}
