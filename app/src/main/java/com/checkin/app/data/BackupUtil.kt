package com.checkin.app.data

import org.json.JSONArray
import org.json.JSONObject

/** 网站配置的导出 / 导入（JSON 文本）。
 *  导出的是“设置”：网站名、网址、按钮文字、选择器、成功关键词、请求方式、代理（含账号密码）、
 *  广告屏蔽开关，以及每天定时的时间。
 *  不导出登录 Cookie 和签到记录：Cookie 等于登录凭证，放在文件里不安全，换机器/重装后本来也不一定还有效，
 *  导入后重新登录一次就行。
 *  注意：代理账号密码是明文写在文件里的，文件请自己妥善保管，别发给别人。 */
object BackupUtil {
    private const val APP = "checkin-app"
    private const val VERSION = 1

    class Parsed(
        val sites: List<Site>,
        val schedHour: Int?,
        val schedMinute: Int?,
        val schedEnabled: Boolean?
    )

    fun toJson(sites: List<Site>, schedHour: Int, schedMinute: Int, schedEnabled: Boolean): String {
        val root = JSONObject()
        root.put("app", APP)
        root.put("version", VERSION)
        root.put("exportedAt", System.currentTimeMillis())
        root.put("schedule", JSONObject()
            .put("hour", schedHour).put("minute", schedMinute).put("enabled", schedEnabled))
        val arr = JSONArray()
        for (s in sites) {
            arr.put(JSONObject()
                .put("name", s.name)
                .put("homeUrl", s.homeUrl)
                .put("checkinUrl", s.checkinUrl)
                .put("buttonText", s.buttonText)
                .put("buttonSelector", s.buttonSelector)
                .put("successKeyword", s.successKeyword)
                .put("httpMethod", s.httpMethod)
                .put("httpBody", s.httpBody)
                .put("proxyType", s.proxyType)
                .put("proxyHost", s.proxyHost)
                .put("proxyPort", s.proxyPort)
                .put("proxyUser", s.proxyUser)
                .put("proxyPass", s.proxyPass)
                .put("blockAds", s.blockAds)
                .put("enabled", s.enabled))
        }
        root.put("sites", arr)
        return root.toString(2)
    }

    /** 解析导出的文件。不是本 App 导出的文件会抛 IllegalArgumentException（message 是中文提示）。 */
    fun parse(text: String): Parsed {
        val root = try { JSONObject(text) } catch (e: Exception) {
            throw IllegalArgumentException("文件不是有效的备份（不是 JSON 格式）")
        }
        if (root.optString("app") != APP || !root.has("sites"))
            throw IllegalArgumentException("这不是本 App 导出的备份文件")
        val arr = root.getJSONArray("sites")
        val base = System.currentTimeMillis()
        val list = ArrayList<Site>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val name = o.optString("name").trim()
            val home = o.optString("homeUrl").trim()
            if (name.isEmpty() || home.isEmpty()) continue
            list += Site(
                name = name,
                homeUrl = home,
                checkinUrl = o.optString("checkinUrl", ""),
                buttonText = o.optString("buttonText", "签到"),
                buttonSelector = o.optString("buttonSelector", ""),
                successKeyword = o.optString("successKeyword", "已签到"),
                httpMethod = o.optString("httpMethod", "POST"),
                httpBody = o.optString("httpBody", ""),
                cookieSnapshot = "",
                proxyType = o.optString("proxyType", "NONE"),
                proxyHost = o.optString("proxyHost", ""),
                proxyPort = o.optInt("proxyPort", 0),
                proxyUser = o.optString("proxyUser", ""),
                proxyPass = o.optString("proxyPass", ""),
                blockAds = o.optBoolean("blockAds", true),
                enabled = o.optBoolean("enabled", true),
                createdAt = base + i // 保持原来的先后顺序
            )
        }
        val sch = root.optJSONObject("schedule")
        return Parsed(
            list,
            sch?.takeIf { it.has("hour") }?.optInt("hour"),
            sch?.takeIf { it.has("minute") }?.optInt("minute"),
            sch?.takeIf { it.has("enabled") }?.optBoolean("enabled")
        )
    }
}
