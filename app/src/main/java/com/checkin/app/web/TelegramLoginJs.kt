package com.checkin.app.web

import android.content.Context

/** Telegram 登录按钮（hax.co.id 登录页上蓝色的 “Log in as …”）自动点击。
 *
 *  这个按钮在 oauth.telegram.org 的 iframe 里，跨域，网页脚本点不进去；
 *  所以做法是：脚本只负责算出 iframe 在屏幕上的位置，由 App 在这个位置发一次真实的触摸（按下+抬起）。
 *  触摸是系统级的，对网页来说和手指点的一样，能正常弹出 Telegram 的登录小窗。
 *  只在页面上真的有这个 iframe（也就是没登录）时才会点。 */
object TelegramLoginJs {
    private const val PREFS = "telegram_login_prefs"
    private const val KEY_AUTO = "auto_click"

    /** “自动点 Telegram 登录按钮”开关，默认开。 */
    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_AUTO, true)

    fun setEnabled(context: Context, v: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_AUTO, v).apply()
    }

    /** 返回 "中心x,中心y,可视区宽度,可视区左偏移,可视区上偏移"（网页像素），没有按钮返回空字符串。 */
    fun locate(): String = """
        (function() {
          var f = document.querySelector('iframe[src*="oauth.telegram.org"]');
          if (!f) return '';
          var cs = getComputedStyle(f);
          if (cs.display === 'none' || cs.visibility === 'hidden') return '';
          f.scrollIntoView({block: 'center', inline: 'center'});
          var r = f.getBoundingClientRect();
          if (r.width < 20 || r.height < 10) return '';
          var vv = window.visualViewport || {width: window.innerWidth, offsetLeft: 0, offsetTop: 0};
          return [r.left + r.width / 2, r.top + r.height / 2,
                  vv.width, vv.offsetLeft || 0, vv.offsetTop || 0].join(',');
        })();
    """.trimIndent()

    /** 在 view 内的 (x, y)（像素）发一次点按。 */
    fun tap(view: android.view.View, x: Float, y: Float) {
        val t = android.os.SystemClock.uptimeMillis()
        val down = android.view.MotionEvent.obtain(t, t, android.view.MotionEvent.ACTION_DOWN, x, y, 0)
        down.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
        view.dispatchTouchEvent(down)
        down.recycle()
        view.postDelayed({
            val up = android.view.MotionEvent.obtain(
                t, android.os.SystemClock.uptimeMillis(), android.view.MotionEvent.ACTION_UP, x, y, 0
            )
            up.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
            view.dispatchTouchEvent(up)
            up.recycle()
        }, 90)
    }
}
