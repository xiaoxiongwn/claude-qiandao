package com.checkin.app.web

/** 手机屏幕小，网页弹窗（比如 bot-hosting.net 续期时的 Cloudflare 验证）常常
 *  排在可见区域之外：弹窗一开，网站把页面滚动锁死，只剩一层灰色遮罩。
 *  这里的脚本做三件事：
 *   1. 解除滚动锁定；
 *   2. 找到验证框 / 弹窗，滚进屏幕；滚不动（在 position:fixed 容器里）就直接改容器位置；
 *   3. 需要时把页面切成桌面宽度，整页缩小，一屏能装下更多内容。
 *  脚本只改样式，不点任何按钮，验证仍然由你手动完成。 */
object PageRescueJs {

    /** 找验证框/弹窗、拉进屏幕的公共函数。 */
    private const val COMMON = """
        function isShown(el) {
          if (!el || !el.getClientRects || el.getClientRects().length === 0) return false;
          var cs = getComputedStyle(el);
          return cs.visibility !== 'hidden' && cs.display !== 'none';
        }
        function offscreen(el) {
          var r = el.getBoundingClientRect();
          return r.bottom > window.innerHeight + 1 || r.top < -1 ||
                 r.right > window.innerWidth + 1 || r.left < -1;
        }
        // Turnstile 的 iframe 常在 closed shadow root 里，直接查 iframe 找不到，
        // 所以优先找它外面的容器和隐藏输入框。
        function findCaptcha() {
          var sels = ['.cf-turnstile', '[data-sitekey]', '.h-captcha', '.g-recaptcha',
                      'iframe[src*="challenges.cloudflare.com"]',
                      'iframe[src*="hcaptcha"]', 'iframe[src*="recaptcha"]'];
          var found = [];
          sels.forEach(function(s) {
            document.querySelectorAll(s).forEach(function(e) { if (isShown(e)) found.push(e); });
          });
          document.querySelectorAll('input[name="cf-turnstile-response"]').forEach(function(i) {
            var p = i.parentElement;
            if (p && isShown(p)) found.push(p);
          });
          return found;
        }
        function fixedAncestor(el) {
          var p = el;
          while (p && p !== document.body && p !== document.documentElement) {
            if (getComputedStyle(p).position === 'fixed') return p;
            p = p.parentElement;
          }
          return null;
        }
        function unlockScroll() {
          [document.documentElement, document.body].forEach(function(e) {
            if (!e) return;
            e.style.setProperty('overflow', 'auto', 'important');
            e.style.setProperty('touch-action', 'auto', 'important');
          });
        }
        function bringIntoView(el) {
          // 先试普通滚动（overflow:hidden 的容器也能用脚本滚动）
          el.scrollIntoView({block: 'center', inline: 'center'});
          if (!offscreen(el)) return 'ok';
          // 还在屏幕外：它在 fixed 容器里，滚动够不到，直接把容器改成顶部对齐、可滚动
          var box = fixedAncestor(el);
          if (!box) return 'offscreen-no-fixed-box';
          var s = box.style;
          s.setProperty('top', '0', 'important');
          s.setProperty('bottom', 'auto', 'important');
          s.setProperty('transform', 'none', 'important');
          s.setProperty('max-height', '100vh', 'important');
          s.setProperty('overflow-y', 'auto', 'important');
          if (getComputedStyle(box).display.indexOf('flex') >= 0)
            s.setProperty('align-items', 'flex-start', 'important');
          el.scrollIntoView({block: 'center', inline: 'center'});
          return offscreen(el) ? 'still-offscreen' : 'moved-box';
        }
        function describe(el) {
          var r = el.getBoundingClientRect();
          var cls = (typeof el.className === 'string') ? el.className.slice(0, 40) : '';
          return el.tagName.toLowerCase() + (el.id ? '#' + el.id : '') +
                 (cls ? '.' + cls.trim().replace(/\s+/g, '.') : '') +
                 '[top=' + Math.round(r.top) + ',bottom=' + Math.round(r.bottom) +
                 ',vh=' + window.innerHeight + ']';
        }
    """

    /** 手动“找弹窗”：解除滚动锁定，把验证框拉进屏幕；
     *  没找到验证框就处理看起来像弹窗的固定定位元素。返回一行摘要，记到诊断里。 */
    fun rescue(): String = """
        (function() {
          $COMMON
          unlockScroll();
          var out = [];
          var caps = findCaptcha();
          caps.forEach(function(c) { out.push('验证框 ' + describe(c) + ' -> ' + bringIntoView(c)); });
          if (caps.length === 0) {
            var all = document.querySelectorAll('body *');
            var n = 0;
            for (var i = 0; i < all.length && n < 4; i++) {
              var el = all[i];
              var cs = getComputedStyle(el);
              if (cs.position !== 'fixed' || !isShown(el)) continue;
              var r = el.getBoundingClientRect();
              if (r.width < 120 || r.height < 80) continue;
              // 铺满全屏的遮罩不动，只处理里面的“窗口”
              if (r.width >= window.innerWidth - 2 && r.height >= window.innerHeight - 2) continue;
              out.push('弹窗 ' + describe(el) + ' -> ' + bringIntoView(el));
              n++;
            }
          }
          if (out.length === 0) out.push('没找到验证框或弹窗');
          return out.join(' | ');
        })();
    """.trimIndent()

    /** 检查弹窗结构：把对话框、验证框容器、iframe、以及“又细又宽、在固定定位层里”的元素
     *  （白线嫌疑）的大小、位置、显示状态逐行列出来，用于查为什么弹窗只剩一条线。
     *  只读，不改页面。 */
    fun inspect(): String = """
        (function() {
          function brief(el) {
            var r = el.getBoundingClientRect(), s = getComputedStyle(el);
            var cls = (typeof el.className === 'string') ? el.className.trim().replace(/\s+/g, '.').slice(0, 50) : '';
            var t = el.tagName.toLowerCase() + (el.id ? '#' + el.id : '') + (cls ? '.' + cls : '') +
              ' [' + Math.round(r.width) + 'x' + Math.round(r.height) + ' @' + Math.round(r.left) + ',' + Math.round(r.top) + ']' +
              ' pos=' + s.position + ' disp=' + s.display + ' op=' + s.opacity + ' vis=' + s.visibility +
              ' tf=' + (s.transform === 'none' ? '-' : s.transform.slice(0, 40)) +
              ' h=' + s.height + ' anim=' + s.animationName;
            if (el.tagName === 'IFRAME') t += ' src=' + (el.src || '').split('?')[0].slice(0, 100);
            return t;
          }
          function inFixed(e) {
            var p = e;
            while (p && p !== document.body) { if (getComputedStyle(p).position === 'fixed') return true; p = p.parentElement; }
            return false;
          }
          function list(sel) { return Array.prototype.slice.call(document.querySelectorAll(sel)); }
          var out = [];
          out.push('视口 ' + innerWidth + 'x' + innerHeight + ' dpr=' + devicePixelRatio +
                   ' window.turnstile=' + (typeof window.turnstile));
          function add(title, els) {
            out.push('## ' + title + ' (' + els.length + ')');
            els.slice(0, 8).forEach(function(e) { out.push(brief(e)); });
          }
          add('对话框', list('dialog,[role=dialog],[role=alertdialog],[aria-modal=true]'));
          add('验证框容器', list('.cf-turnstile,[data-sitekey],input[name=cf-turnstile-response]')
                .map(function(e) { return e.tagName === 'INPUT' ? e.parentElement : e; }));
          add('iframe', list('iframe'));
          var thin = list('body *').filter(function(e) {
            var r = e.getBoundingClientRect();
            return r.height <= 6 && r.width >= 150 && getComputedStyle(e).display !== 'none' && inFixed(e);
          });
          add('固定层里又细又宽的元素（白线嫌疑）', thin);
          thin.slice(0, 3).forEach(function(e) {
            if (e.parentElement) out.push('  上一层: ' + brief(e.parentElement));
          });
          return out.join('\n');
        })();
    """.trimIndent()

    /** 页面加载后挂一个观察器：一旦出现验证框、而且在屏幕外，就自动拉进来。
     *  只在“确实看不见”时才动，不影响正常显示的页面。 */
    fun watcher(): String = """
        (function() {
          if (window.__rescueWatch) return 'already';
          // Cloudflare 整页验证页自己带 _cf_chl_opt；这种页面绝不去碰。
          if (window._cf_chl_opt || /just a moment|请稍候|attention required/i.test(document.title))
            return 'cf-challenge-page';
          window.__rescueWatch = true;
          $COMMON
          var timer = null;
          function check() {
            var caps = findCaptcha();
            for (var i = 0; i < caps.length; i++) {
              if (offscreen(caps[i])) { unlockScroll(); bringIntoView(caps[i]); }
            }
          }
          new MutationObserver(function() {
            clearTimeout(timer);
            timer = setTimeout(check, 500);
          }).observe(document.documentElement, {childList: true, subtree: true});
          return 'watching';
        })();
    """.trimIndent()

    /** 桌面视图：把页面布局宽度设成 width（像素），手机上整页缩小显示，
     *  布局视口变得又宽又高，原来排在屏幕下面的弹窗就能整个装进一屏。
     *  可以双指放大再点验证框。 */
    fun wideViewport(width: Int): String = """
        (function() {
          var m = document.querySelector('meta[name=viewport]');
          if (!m) {
            m = document.createElement('meta');
            m.name = 'viewport';
            (document.head || document.documentElement).appendChild(m);
          }
          m.setAttribute('content',
            'width=$width, user-scalable=yes, minimum-scale=0.1, maximum-scale=5');
          return 'wide';
        })();
    """.trimIndent()
}
