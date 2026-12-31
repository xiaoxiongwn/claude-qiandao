package com.checkin.app.web

import android.webkit.WebView
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** 多步点击：有些站要先点一个按钮，进入下一级页面（或弹出窗口）后再点另一个按钮。
 *
 *  “签到按钮文字”里用 > 隔开每一步，如  tttt > pppp  ：先点“tttt”，等“pppp”出现再点。
 *  “按钮 CSS 选择器”多步时用 || 隔开，第几个对应第几步，没写的步骤只按文字找。
 *  只写一个文字（没有 > 或 |）时，完全是原来的单步行为。 */
object ClickSteps {
    /** 文字分隔符：>> > ＞ → || | 或换行。 */
    private val TEXT_SEP = Regex("\\s*(?:>>|>|＞|→|\\|\\||\\||\\n)\\s*")

    /** 按位置返回每一步的文字。某一步没有文字（比如只有图标的菜单按钮）就留空，
     *  用选择器找：文字栏写  "> Login"（第 1 步留空，第 2 步点 Login）。末尾的空步骤会被去掉。 */
    fun parseTexts(raw: String): List<String> {
        if (raw.isBlank()) return emptyList()
        val parts = raw.split(TEXT_SEP).map { it.trim() }
        var end = parts.size
        while (end > 0 && parts[end - 1].isEmpty()) end--
        return parts.subList(0, end)
    }

    /** 选择器按 || 分隔，保留空位，这样第 N 个位置对应第 N 步。 */
    fun parseSelectors(raw: String): List<String> =
        if (raw.isBlank()) emptyList() else raw.split("||").map { it.trim() }

    fun stepCount(text: String, selector: String): Int =
        maxOf(parseTexts(text).size, parseSelectors(selector).size)

    fun isMulti(text: String, selector: String): Boolean = stepCount(text, selector) > 1

    /** 在网页里执行一段 JS 并等结果；4 秒没返回（比如正在翻页）就当 null。必须在主线程调用。 */
    suspend fun eval(view: WebView, js: String): String? =
        withTimeoutOrNull(4000L) {
            suspendCancellableCoroutine<String?> { cont ->
                view.evaluateJavascript(js) { r -> if (cont.isActive) cont.resume(r) }
            }
        }
}

/** 按顺序执行多步点击。每一步都“轮询等待”按钮出现再点，所以下一级是整页跳转还是弹出窗口都行。
 *  一个页面（WebViewScreen）一个实例。 */
class ClickRunner {
    // 0 空闲（可以开始）；1 运行中；2 已完成（不再自动重复点，避免点两遍）
    private val state = AtomicInteger(0)

    fun isRunning(): Boolean = state.get() == 1
    fun reset() { state.set(0) }

    /** report=true：最后检查成功关键词并回报结果（自动签到用）；false：只点，不回报（手动点用）。
     *  正在运行或已完成时，重复调用会被忽略（翻页会触发多次调用）。 */
    fun start(
        view: WebView,
        scope: CoroutineScope,
        text: String,
        selector: String,
        successKeyword: String,
        report: Boolean,
        onStatus: (String) -> Unit,
        onResult: (Boolean, String) -> Unit
    ) {
        if (!state.compareAndSet(0, 1)) return
        val texts = ClickSteps.parseTexts(text)
        val sels = ClickSteps.parseSelectors(selector)
        val n = maxOf(texts.size, sels.size)
        scope.launch {
            var endState = 0 // 没找到按钮：回到空闲，之后页面再加载（比如你登录后）还能重试
            try {
                delay(1500) // 给页面渲染留一点时间
                for (i in 0 until n) {
                    val label = texts.getOrNull(i) ?: ""
                    val sel = sels.getOrNull(i) ?: ""
                    if (label.isBlank() && sel.isBlank()) continue // 这一步既没文字也没选择器，跳过
                    val shown = if (label.isNotBlank()) "“$label”" else sel
                    onStatus("第 ${i + 1}/$n 步：等待按钮 $shown …")
                    val deadline = System.currentTimeMillis() + (if (i == 0) 20_000L else 25_000L)
                    var clicked = false
                    while (System.currentTimeMillis() < deadline) {
                        val r = ClickSteps.eval(view, AutoCheckinJs.clickScript(label, sel, requireVisible = true))
                        if (r != null && r.contains("clicked")) { clicked = true; break }
                        delay(1000)
                    }
                    if (!clicked) {
                        onStatus("第 ${i + 1} 步没找到按钮 $shown")
                        if (report) onResult(false, "第 ${i + 1}/$n 步按钮未找到：$shown，请检查按钮文字")
                        return@launch
                    }
                    onStatus("第 ${i + 1}/$n 步已点击 $shown")
                    if (i < n - 1) delay(2000) // 等下一级页面/弹窗出现
                }
                endState = 2
                if (report) {
                    onStatus("已点完 $n 步，正在确认结果…")
                    delay(3000)
                    val r2 = ClickSteps.eval(view, AutoCheckinJs.successCheckScript(successKeyword))
                    val ok = r2?.contains("success") == true
                    onStatus(if (ok) "签到成功" else "点了，但没看到“$successKeyword”")
                    onResult(ok, if (ok) "成功：出现“$successKeyword”" else "已点击，未确认成功，请看页面")
                } else {
                    onStatus("已点完 $n 步")
                }
            } finally {
                state.set(endState)
            }
        }
    }
}
