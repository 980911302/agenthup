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
    try {
      if (data.name === 'readCurrentApp') reply(true, readApp(data.args))
      else if (data.name === 'operateCurrentApp') reply(true, operateApp(data.args))
      else reply(false, '页面桥不认识这个工具:' + data.name)
    } catch (e) {
      reply(false, (e && e.message) || String(e))
    }
  })
})()
