package com.checkin.app.web

/** 页面空白时用的检查脚本（只读，不改页面）。
 *  回答一个问题：页面的内容到底有没有渲染出来？
 *   - 应用根节点（#root / #app）是空的、文字长度 0  → 脚本没跑起来（看诊断里的 JS 报错、被拦截/加载失败的请求）；
 *   - 有内容，但容器高度是 0 / display:none / opacity:0 / 被 overflow 裁掉 → 是布局或样式问题；
 *   - 内容在，但文档高度很小 → 页面自己的高度（如 100vh）算错了。 */
object PageInspectJs {
    fun layout(): String = """
        (function() {
          function brief(el) {
            var r = el.getBoundingClientRect(), s = getComputedStyle(el);
            var cls = (typeof el.className === 'string') ? el.className.trim().replace(/\s+/g, '.').slice(0, 36) : '';
            var t = el.tagName.toLowerCase() + (el.id ? '#' + el.id : '') + (cls ? '.' + cls : '') +
              ' [' + Math.round(r.width) + 'x' + Math.round(r.height) + ' @' + Math.round(r.left) + ',' + Math.round(r.top) + ']' +
              ' disp=' + s.display + ' pos=' + s.position + ' vis=' + s.visibility + ' op=' + s.opacity +
              ' ov=' + s.overflow;
            if (el.scrollHeight > el.clientHeight + 2) t += ' scrollH=' + el.scrollHeight;
            return t;
          }
          var out = [];
          var b = document.body;
          var se = document.scrollingElement;
          out.push('视口 ' + innerWidth + 'x' + innerHeight + ' dpr=' + devicePixelRatio +
                   ' 文档高=' + (se ? se.scrollHeight : '?') + ' readyState=' + document.readyState);
          var meta = document.querySelector('meta[name=viewport]');
          out.push('viewport meta=' + (meta ? meta.content : '无'));
          out.push('body文字长度=' + (b ? (b.innerText || '').length : -1) +
                   ' 元素数=' + document.getElementsByTagName('*').length +
                   ' 图片数=' + document.images.length + ' iframe数=' + document.getElementsByTagName('iframe').length +
                   ' script数=' + document.getElementsByTagName('script').length);
          var root = document.getElementById('root') || document.getElementById('app') ||
                     document.getElementById('__next') || document.getElementById('__nuxt');
          out.push('应用根节点=' + (root
            ? ('#' + root.id + ' 子元素数=' + root.children.length + ' 文字长度=' + (root.innerText || '').length)
            : '没找到(#root/#app)'));
          var start = root || b;
          if (!start) return out.join('\n');
          out.push('## 结构（从 ' + (root ? '#' + root.id : 'body') + ' 往下，最多 3 层）');
          var lines = 0;
          function walk(el, depth) {
            if (depth > 3 || lines > 40) return;
            var kids = Array.prototype.slice.call(el.children).filter(function(k) {
              return k.tagName !== 'SCRIPT' && k.tagName !== 'STYLE' && k.tagName !== 'LINK';
            }).slice(0, 8);
            kids.forEach(function(k) {
              if (lines > 40) return;
              out.push('  '.repeat(depth) + '- ' + brief(k));
              lines++;
              walk(k, depth + 1);
            });
          }
          walk(start, 0);
          return out.join('\n');
        })();
    """.trimIndent()
}
