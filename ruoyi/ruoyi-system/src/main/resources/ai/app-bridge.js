/*
 * AgentHub 应用页面桥 —— 由后端注入到预览页与发布页的 HTML 里。
 *
 * 语义对齐 baize 的「应用页面工具库」(sql/postgresql/light-app-runtime-page-tools.sql):
 *   readCurrentApp   { includeText? }  → 标题、弹窗、可见可操作元素(ref/名称/当前值/必填/禁用/
 *                                        在可视区外/risk)、页面主要文字
 *   operateCurrentApp { actions:[{action, ref, value, key, confirmed}] }
 *                    → 按序执行,遇失败即停,返回每步结果与操作后的页面
 *
 * 与 baize 逐条对齐的细节(自己写会漏的那几处):
 *   - select 的 value 是**选项文字**而不是 option 的 value 属性 —— 真实应用里
 *     <option value="1">事假</option> 很常见,按 value 属性设会静默选不上。
 *     读取时因此也要把选项文字返回给模型。
 *   - confirmed 是**每个 action 各自一个**:一次调用里填完整个表单再只对「提交」确认。
 *   - press 的按键走独立的 key 字段,不跟 fill 的 value 混用。
 *   - scroll 带 ref 时滚到该元素;不带 ref 时 value 可为 up/down/top/bottom。
 *
 * 刻意不做:不代填密码、不选择文件、不做截图(截图需要页面内捆绑 DOM→图片渲染器,
 * 是独立的一件事,见 docs)。
 */
(function () {
  'use strict'
  if (window.__agenthubAppBridge) return
  window.__agenthubAppBridge = true

  /*
   * 应用侧入口:页面把自己的业务方法声明进来(见模板 src/app-methods.ts)。
   * 本脚本是内联经典脚本,先于应用的 module 脚本执行,所以应用一加载就能注册到。
   * 页面按钮与助手调用的是同一个 handler —— 校验、权限、错误提示只有一份。
   */
  window.agenthubApp = window.agenthubApp || {}
  window.agenthubApp.registerMethods = registerMethods

  /** 写入类操作的关键词。命中即视为会改动数据,必须该步带 confirmed:true 才执行。 */
  var WRITE_WORDS = ['保存', '提交', '删除', '确定', '确认', '审核', '发布', '上架', '下架',
    '提交订单', '支付', '结算', '撤销', '作废', '重置', '导入', '上传',
    'save', 'submit', 'delete', 'remove', 'confirm', 'publish', 'pay', 'apply']

  /** 每次页面加载换一个短前缀:整页跳转后旧 ref 不会误点到新页面的元素。 */
  var PAGE_TOKEN = Math.random().toString(36).slice(2, 5)

  /** ref → 元素。每次 readApp 重建;页面变化后旧 ref 自然失效。 */
  var refs = new Map()
  var seq = 0

  /** 单次最多 20 步(与工具 schema 的 maxItems 一致,双保险)。 */
  var MAX_ACTIONS = 20

  function visible(el) {
    if (!el || !el.isConnected) return false
    var rect = el.getBoundingClientRect()
    if (rect.width <= 0 || rect.height <= 0) return false
    var style = window.getComputedStyle(el)
    return style.visibility !== 'hidden' && style.display !== 'none' && style.opacity !== '0'
  }

  /** 在可视区外(需要滚动才能看到)。只标注不丢弃 —— 否则折叠区里的必填项会凭空消失。 */
  function offScreen(el) {
    var rect = el.getBoundingClientRect()
    return rect.bottom < 0 || rect.top > (window.innerHeight || 0)
      || rect.right < 0 || rect.left > (window.innerWidth || 0)
  }

  function label(el) {
    var text = (el.getAttribute('aria-label') || el.textContent || '').replace(/\s+/g, ' ').trim()
    if (text) return text.slice(0, 60)
    var ph = el.getAttribute('placeholder')
    if (ph) return ph.slice(0, 60)
    var nm = el.getAttribute('name')
    if (nm) return nm.slice(0, 60)
    var title = el.getAttribute('title')
    return title ? title.slice(0, 60) : el.tagName.toLowerCase()
  }

  function isWriteLabel(text) {
    var lower = (text || '').toLowerCase()
    for (var i = 0; i < WRITE_WORDS.length; i++) {
      if (lower.indexOf(WRITE_WORDS[i].toLowerCase()) !== -1) return true
    }
    return false
  }

  function isPassword(el) {
    return (el.getAttribute('type') || '').toLowerCase() === 'password'
  }

  function isFileInput(el) {
    return (el.getAttribute('type') || '').toLowerCase() === 'file'
  }

  /** 有弹层时只列弹层里的元素 —— 否则模型会去点被遮住的背景按钮。 */
  function scopeRoot() {
    var dialogs = document.querySelectorAll('[role="dialog"], dialog, .modal, .ant-modal, .el-dialog')
    for (var i = dialogs.length - 1; i >= 0; i--) {
      if (visible(dialogs[i])) return dialogs[i]
    }
    return document.body
  }

  var SELECTOR = 'button, a[href], input, select, textarea, [role="button"], [contenteditable="true"]'

  /** 读取页面并重建 ref 表;返回给模型看的清单。 */
  function readApp(options) {
    options = options || {}
    var includeText = options.includeText !== false
    var root = scopeRoot()
    refs = new Map()
    seq = 0
    var items = []
    var nodes = root.querySelectorAll(SELECTOR)
    for (var i = 0; i < nodes.length; i++) {
      var el = nodes[i]
      if (!visible(el)) continue
      if (isPassword(el)) continue // 不代填密码
      seq += 1
      var ref = PAGE_TOKEN + seq
      refs.set(ref, el)
      var tag = el.tagName.toLowerCase()
      var type = (el.getAttribute('type') || '').toLowerCase()
      var name = label(el)
      var item = {
        ref: ref,
        tag: tag,
        name: name,
        risk: isWriteLabel(name) ? 'write' : 'read'
      }
      if (offScreen(el)) item.offScreen = true
      if (tag === 'input' || tag === 'textarea') {
        item.type = type || 'text'
        item.value = el.value == null ? '' : String(el.value).slice(0, 200)
        item.required = !!el.required
        item.disabled = !!el.disabled
        if (type === 'file') {
          // 文件框列出来但明确标注不可代选,免得模型尝试后反复失败
          item.editable = false
        }
      } else if (tag === 'select') {
        // 选项文字而不是 value 属性 —— select 动作传的是文字
        item.value = el.value
        item.options = []
        for (var j = 0; j < el.options.length && j < 50; j++) {
          item.options.push((el.options[j].textContent || '').trim())
        }
        item.disabled = !!el.disabled
      } else {
        item.disabled = !!el.disabled
        if (tag === 'a') item.href = el.getAttribute('href')
      }
      items.push(item)
      if (items.length >= 200) break
    }
    var out = {
      page: PAGE_TOKEN,
      title: document.title,
      url: location.href,
      scope: root === document.body ? 'page' : 'dialog',
      elements: items
    }
    if (includeText) {
      var text = (root.innerText || root.textContent || '').replace(/\s+/g, ' ').trim()
      out.text = text.slice(0, 3000)
    }
    return out
  }

  /** React 受控输入必须走原生 setter 再派发事件,否则框架不知道值变了。 */
  function setValue(el, value) {
    var proto = el.tagName === 'TEXTAREA' ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype
    var setter = Object.getOwnPropertyDescriptor(proto, 'value')
    if (setter && setter.set) setter.set.call(el, value)
    else el.value = value
    el.dispatchEvent(new Event('input', { bubbles: true }))
    el.dispatchEvent(new Event('change', { bubbles: true }))
  }

  function clickEl(el) {
    el.scrollIntoView({ block: 'center', behavior: 'instant' })
    el.focus({ preventScroll: true })
    el.click()
  }

  /** 按「选项文字」选中;文字没命中再退回 value 属性(兼容 value 与文字一致的写法)。 */
  function selectByText(el, wanted) {
    var target = wanted == null ? '' : String(wanted)
    var opts = el.options
    var matched = -1
    for (var i = 0; i < opts.length; i++) {
      if ((opts[i].textContent || '').trim() === target) { matched = i; break }
    }
    if (matched < 0) {
      for (var k = 0; k < opts.length; k++) {
        if (opts[k].value === target) { matched = k; break }
      }
    }
    if (matched < 0) {
      var texts = []
      for (var m = 0; m < opts.length && m < 20; m++) texts.push((opts[m].textContent || '').trim())
      throw new Error('下拉框「' + label(el) + '」没有选项「' + target + '」,可选:' + texts.join(' / '))
    }
    el.selectedIndex = matched
    el.dispatchEvent(new Event('input', { bubbles: true }))
    el.dispatchEvent(new Event('change', { bubbles: true }))
    return (opts[matched].textContent || '').trim()
  }

  function scrollTo(opts) {
    if (opts.el) {
      opts.el.scrollIntoView({ block: 'center', behavior: 'instant' })
      return '已滚动到「' + label(opts.el) + '」'
    }
    var dir = (opts.dir || '').toLowerCase()
    var vh = window.innerHeight || 600
    if (dir === 'top') { window.scrollTo({ top: 0, behavior: 'instant' }); return '已滚动到页面顶部' }
    if (dir === 'bottom') {
      window.scrollTo({ top: document.body.scrollHeight, behavior: 'instant' })
      return '已滚动到页面底部'
    }
    if (dir === 'up') { window.scrollBy(0, -vh * 0.8); return '已向上滚动一屏' }
    window.scrollBy(0, vh * 0.8)
    return '已向下滚动一屏'
  }

  function runAction(action) {
    var el = action.ref ? refs.get(action.ref) : null
    if (action.ref && (!el || !el.isConnected)) {
      throw new Error('编号 ' + action.ref + ' 已失效:页面可能已变化,请重新读取页面')
    }
    var name = el ? label(el) : ''
    // 写入闸门:该步自己带 confirmed:true 才放行
    if (action.action === 'click' && el && isWriteLabel(name) && action.confirmed !== true) {
      throw new Error('「' + name + '」是写入操作,需要使用者确认后才能执行')
    }
    switch (action.action) {
      case 'click':
        if (!el) throw new Error('click 需要 ref')
        clickEl(el)
        return '已点击「' + name + '」'
      case 'fill':
        if (!el) throw new Error('fill 需要 ref')
        if (el.tagName !== 'INPUT' && el.tagName !== 'TEXTAREA') throw new Error('编号 ' + action.ref + ' 不是输入框')
        if (isFileInput(el)) throw new Error('「' + name + '」是文件选择框,不能代选')
        if (el.disabled) throw new Error('「' + name + '」是禁用状态,填不进去')
        setValue(el, action.value == null ? '' : String(action.value))
        return '已填写「' + name + '」'
      case 'select': {
        if (!el) throw new Error('select 需要 ref')
        if (el.tagName !== 'SELECT') throw new Error('编号 ' + action.ref + ' 不是下拉框')
        var picked = selectByText(el, action.value)
        return '已选择「' + name + '」=' + picked
      }
      case 'check':
      case 'uncheck': {
        if (!el) throw new Error(action.action + ' 需要 ref')
        var want = action.action === 'check'
        if (el.type === 'checkbox' || el.type === 'radio') {
          if (el.checked !== want) clickEl(el)
        } else {
          // 非原生勾选框(自定义样式的开关):按 aria-checked 判断
          var now = el.getAttribute('aria-checked') === 'true'
          if (now !== want) clickEl(el)
        }
        return (want ? '已勾选「' : '已取消「') + name + '」'
      }
      case 'press': {
        if (!el) throw new Error('press 需要 ref')
        var key = action.key || action.value || 'Enter'
        el.focus({ preventScroll: true })
        el.dispatchEvent(new KeyboardEvent('keydown', { key: key, bubbles: true }))
        el.dispatchEvent(new KeyboardEvent('keyup', { key: key, bubbles: true }))
        return '已在「' + name + '」按 ' + key
      }
      case 'scroll':
        return scrollTo({ el: el, dir: action.value })
      default:
        throw new Error('不支持的动作:' + action.action)
    }
  }

  /* ==========================================================================
     截图:浏览器没有「页面截自己」的 API,只能把 DOM 重画成图。
     做法是把可见区域克隆出来、把计算样式内联进去,包成 SVG foreignObject,
     画到 canvas 再导出 PNG —— 这条路和 baize 一致(它的截图桥也是注入脚本出图)。

     已知失真,不打算掩盖:
       - 图片(<img>/背景图)在 data URL 文档里取不到,替换成浅灰占位,避免整张失败;
       - web font 不会加载,回退到系统字体;
       - 阴影/渐变/backdrop-filter 这类可能不准。
     所以失败或失真时给的是「改用 readCurrentApp」的明确建议,而不是让模型反复重试。
     ========================================================================== */
  var STYLE_PROPS = ['display', 'position', 'top', 'right', 'bottom', 'left', 'float', 'box-sizing',
    'width', 'height', 'min-width', 'min-height', 'max-width', 'max-height', 'margin', 'padding',
    'border', 'border-radius', 'background-color', 'box-shadow',
    'color', 'font-family', 'font-size', 'font-weight', 'font-style', 'line-height',
    'text-align', 'text-decoration', 'text-overflow', 'white-space', 'vertical-align',
    'overflow', 'opacity', 'visibility', 'z-index', 'transform',
    'flex-direction', 'flex-wrap', 'align-items', 'justify-content', 'gap',
    'grid-template-columns', 'grid-template-rows', 'grid-column', 'grid-row']

  /** 把计算样式内联到克隆节点上,并同步表单当前值(input.value 不在 HTML 属性里)。 */
  function inlineStyles(src, dst, depth) {
    if (!src || !dst || depth > 60) return
    if (src.nodeType === 1 && dst.nodeType === 1) {
      var tag = src.tagName
      if (tag === 'SCRIPT' || tag === 'NOSCRIPT' || tag === 'LINK' || tag === 'META') {
        dst.parentNode && dst.parentNode.removeChild(dst)
        return
      }
      var cs = window.getComputedStyle(src)
      var css = ''
      for (var i = 0; i < STYLE_PROPS.length; i++) {
        var v = cs.getPropertyValue(STYLE_PROPS[i])
        if (v) css += STYLE_PROPS[i] + ':' + v + ';'
      }
      if (tag === 'IMG') {
        // 图在 data URL 文档里加载不到,画个占位并保留尺寸,别让布局塌掉
        css += 'background:' + (cs.getPropertyValue('background-color') || '#eef2f7') + ';'
        dst.removeAttribute('src')
      }
      dst.setAttribute('style', css)
      // 表单当前值
      if (tag === 'INPUT') {
        var itype = (src.getAttribute('type') || '').toLowerCase()
        if (itype === 'checkbox' || itype === 'radio') {
          if (src.checked) dst.setAttribute('checked', 'checked')
          else dst.removeAttribute('checked')
        } else if (itype !== 'file' && itype !== 'password') {
          dst.setAttribute('value', src.value == null ? '' : String(src.value))
        }
      } else if (tag === 'TEXTAREA') {
        dst.textContent = src.value == null ? '' : String(src.value)
      } else if (tag === 'SELECT') {
        for (var oi = 0; oi < dst.options.length && oi < src.options.length; oi++) {
          if (src.options[oi].selected) dst.options[oi].setAttribute('selected', 'selected')
          else dst.options[oi].removeAttribute('selected')
        }
      }
    }
    var sn = src.childNodes || []
    var dn = dst.childNodes || []
    // 删除节点会改变下标,所以倒着走
    for (var k = Math.min(sn.length, dn.length) - 1; k >= 0; k--) {
      inlineStyles(sn[k], dn[k], depth + 1)
    }
  }

  /** 把可见区域渲染成 PNG(data URL)。失败给可执行建议,不给模型留空洞的错误。 */
  function captureApp(args) {
    args = args || {}
    var w = Math.max(1, window.innerWidth || 0)
    var h = Math.max(1, window.innerHeight || 0)
    return new Promise(function (resolve, reject) {
      var svg
      try {
        var clone = document.body.cloneNode(true)
        // 用副本走一遍内联,原 DOM 不动
        inlineStyles(document.body, clone, 0)
        var inner = new XMLSerializer().serializeToString(clone)
        var sx = window.scrollX || 0
        var sy = window.scrollY || 0
        svg = '<svg xmlns="http://www.w3.org/2000/svg" width="' + w + '" height="' + h + '">'
          + '<foreignObject x="0" y="0" width="100%" height="100%">'
          + '<div xmlns="http://www.w3.org/1999/xhtml" style="width:' + w + 'px;height:' + h
          + 'px;overflow:hidden;position:relative;background:#ffffff;">'
          + '<div style="position:absolute;left:' + (-sx) + 'px;top:' + (-sy)
          + 'px;width:' + w + 'px;">' + inner + '</div></div></foreignObject></svg>'
      } catch (e) {
        reject(new Error('截图失败:页面结构无法序列化(' + ((e && e.message) || e)
          + '),请改用 readCurrentApp 读取页面信息'))
        return
      }
      var img = new Image()
      img.onload = function () {
        try {
          var canvas = document.createElement('canvas')
          canvas.width = w
          canvas.height = h
          var ctx = canvas.getContext('2d')
          ctx.fillStyle = '#ffffff'
          ctx.fillRect(0, 0, w, h)
          ctx.drawImage(img, 0, 0)
          resolve({
            dataUrl: canvas.toDataURL('image/png'),
            width: w,
            height: h,
            filename: args.filename || ''
          })
        } catch (e) {
          // 画布被跨域资源污染时 toDataURL 会抛;这条提示比「失败」有用
          reject(new Error('截图失败:画布被跨域资源污染,请改用 readCurrentApp 读取页面信息'))
        }
      }
      img.onerror = function () {
        reject(new Error('截图失败:页面无法渲染为图片,请改用 readCurrentApp 读取页面信息'))
      }
      img.src = 'data:image/svg+xml;charset=utf-8,' + encodeURIComponent(svg)
    })
  }

  /* ==========================================================================
     应用业务方法 —— 页面声明的「本地 JS 接口」。
     用途是补页面工具的短板:点按钮点不出来的业务(按单号生成单据、批量处理、
     跨表统计),由应用在 app-methods.ts 里声明成方法,助手通过
     getAppMethods 拿清单、callAppMethod 调用。

     两个关键设计:
       - **revision**:清单带版本,页面切换/重新注册都会换版本。模型手里的旧
         revision 一律拒绝,逼它重新读 —— 和元素 ref 加页面前缀是同一个思路。
       - **handler 就是页面自己在用的那个函数**:权限走使用者自己的应用令牌,
         行级策略照旧生效,助手拿不到越权数据,也不需要给每个方法单独做后端工具。
     ========================================================================== */
  var methodDefs = Object.create(null)
  var methodsRevision = ''

  /** 应用调它来注册方法;不合格的定义(没有 handler)直接忽略,免得坏一个全废。 */
  function registerMethods(defs) {
    if (!defs || typeof defs !== 'object') return
    var next = Object.create(null)
    var count = 0
    for (var name in defs) {
      if (!Object.prototype.hasOwnProperty.call(defs, name)) continue
      var d = defs[name]
      if (!d || typeof d.handler !== 'function') continue
      next[name] = {
        description: typeof d.description === 'string' ? d.description : '',
        inputSchema: d.inputSchema && typeof d.inputSchema === 'object'
          ? d.inputSchema
          : { type: 'object', properties: {} },
        handler: d.handler
      }
      count += 1
    }
    methodDefs = next
    // 每次注册都换版本:应用热更新后旧 revision 必须失效
    methodsRevision = count > 0 ? 'r' + Date.now().toString(36) + Math.random().toString(36).slice(2, 5) : ''
  }

  function getAppMethods() {
    if (!methodsRevision) {
      throw new Error('当前应用页面没有声明业务方法:应用需在 src/app-methods.ts 里调 registerAppMethods()'
        + '(存量应用没有这段代码,只能改用 readCurrentApp 读页面)')
    }
    var out = []
    for (var name in methodDefs) {
      out.push({
        name: name,
        description: methodDefs[name].description,
        inputSchema: methodDefs[name].inputSchema
      })
    }
    return { revision: methodsRevision, methods: out }
  }

  function callAppMethod(args) {
    args = args || {}
    if (!methodsRevision) {
      throw new Error('当前应用页面没有声明业务方法,无法调用;可改用 readCurrentApp 读页面')
    }
    if (args.revision !== methodsRevision) {
      throw new Error('方法清单已变化(revision 不匹配),请重新调用 getAppMethods 再试')
    }
    if (!args.name) throw new Error('name 不能为空')
    var def = methodDefs[args.name]
    if (!def) {
      var names = []
      for (var n in methodDefs) names.push(n)
      throw new Error('没有名为「' + args.name + '」的方法,可用:' + names.join(' / '))
    }
    var payload = args.args && typeof args.args === 'object' ? args.args : {}
    // handler 可能是同步也可能返回 Promise;抛错原样上抛,让模型看到真正的失败原因
    return Promise.resolve(def.handler(payload, { signal: null })).then(function (result) {
      return { method: args.name, result: result === undefined ? null : result }
    })
  }

  function operateApp(args) {
    args = args || {}
    var actions = Array.isArray(args.actions) ? args.actions : []
    if (!actions.length) throw new Error('actions 不能为空')
    if (actions.length > MAX_ACTIONS) actions = actions.slice(0, MAX_ACTIONS)
    var results = []
    for (var i = 0; i < actions.length; i++) {
      var a = actions[i] || {}
      try {
        results.push({ step: i + 1, ok: true, note: runAction(a) })
      } catch (e) {
        results.push({ step: i + 1, ok: false, note: e.message })
        // 一步失败就停:后面的动作多半依赖前一步,硬着头皮做容易误操作
        break
      }
    }
    // 操作后重新读页面:模型据此判断结果,而不是靠推测(新 ref 也在这里)
    return { results: results, page: readApp({}) }
  }

  window.addEventListener('message', function (event) {
    var data = event.data || {}
    if (data.type !== 'agenthub-app:tool-request') return
    var callId = data.callId
    function reply(ok, payload) {
      var msg = { type: 'agenthub-app:tool-result', callId: callId, ok: ok }
      if (ok) msg.data = payload
      else msg.error = payload
      ;(event.source || window.parent).postMessage(msg, '*')
    }
    function settle(v) {
      Promise.resolve(v).then(function (d) { reply(true, d) },
        function (e) { reply(false, (e && e.message) || String(e)) })
    }
    try {
      if (data.name === 'readCurrentApp') reply(true, readApp(data.args))
      else if (data.name === 'operateCurrentApp') reply(true, operateApp(data.args))
      else if (data.name === 'captureCurrentApp') settle(captureApp(data.args))
      else if (data.name === 'getAppMethods') reply(true, getAppMethods())
      else if (data.name === 'callAppMethod') settle(callAppMethod(data.args))
      else reply(false, '页面桥不认识这个工具:' + data.name)
    } catch (e) {
      reply(false, (e && e.message) || String(e))
    }
  })
})()
