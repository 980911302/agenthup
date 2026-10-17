/*
 * AgentHub 应用页面桥 —— 由后端注入到预览页与发布页的 HTML 里。
 *
 * 为什么由后端注入:应用是使用者/模型生成的静态站点,不可能要求它在业务代码里
 * 手写这套协议。注入只改 HTML 响应,不动应用文件、不动构建产物。
 *
 * 与宿主既有握手的关系:
 *   应用 SDK 发 agenthub-app:hello → 宿主回 agenthub-app:context(令牌/apiBase/schema)。
 *   本脚本复用同一命名空间,额外接管两个方向:
 *     宿主 → 页面  { type:'agenthub-app:tool-request', callId, name, args }
 *     页面 → 宿主  { type:'agenthub-app:tool-result',  callId, ok, data|error }
 *
 * 能力边界(刻意不做):
 *   - 不代填密码框(不在可填元素里暴露)
 *   - 不做截图:浏览器里的页面无法对自己截图,宿主是纯 Web 应用也没有捕获能力
 *   - 不碰跨域 iframe 内部
 */
(function () {
  'use strict'
  if (window.__agenthubAppBridge) return
  window.__agenthubAppBridge = true

  /** 写入类操作的关键词。命中即视为会改动数据,必须带 confirmed:true 才执行。 */
  var WRITE_WORDS = ['保存', '提交', '删除', '确定', '确认', '审核', '发布', '上架', '下架',
    '提交订单', '支付', '结算', '撤销', '作废', '重置', '导入', '上传',
    'save', 'submit', 'delete', 'remove', 'confirm', 'publish', 'pay', 'apply']

  /** 每次页面加载换一个前缀:整页跳转后旧编号不会误点到新页面的元素。 */
  var PAGE_TOKEN = Math.random().toString(36).slice(2, 8)

  /** 编号 → 元素。同一次会话内跨调用复用,页面变化后重新编号。 */
  var index = new Map()
  var seq = 0

  function visible(el) {
    if (!el || !el.isConnected) return false
    var rect = el.getBoundingClientRect()
    if (rect.width <= 0 || rect.height <= 0) return false
    var style = window.getComputedStyle(el)
    return style.visibility !== 'hidden' && style.display !== 'none' && style.opacity !== '0'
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

  /** 有弹层时只列弹层里的元素 —— 否则模型会去点被遮住的背景按钮。 */
  function scopeRoot() {
    var dialogs = document.querySelectorAll('[role="dialog"], dialog, .modal, .ant-modal, .el-dialog')
    for (var i = dialogs.length - 1; i >= 0; i--) {
      if (visible(dialogs[i])) return dialogs[i]
    }
    return document.body
  }

  var SELECTOR = 'button, a[href], input, select, textarea, [role="button"], [contenteditable="true"]'

  /** 收集交互元素并重新编号;返回给模型看的清单。 */
  function readApp(options) {
    options = options || {}
    var root = scopeRoot()
    index = new Map()
    seq = 0
    var items = []
    var nodes = root.querySelectorAll(SELECTOR)
    for (var i = 0; i < nodes.length; i++) {
      var el = nodes[i]
      if (!visible(el)) continue
      if (isPassword(el)) continue
      seq += 1
      var id = PAGE_TOKEN + '-' + seq
      index.set(id, el)
      var tag = el.tagName.toLowerCase()
      var type = (el.getAttribute('type') || '').toLowerCase()
      var item = {
        id: id,
        tag: tag,
        name: label(el),
        // 写入风险:按钮文字命中关键词(保存/提交/删除/确定…)。
        // 它只用于「让模型知道这一步要征得同意」,真正的拦截在 runAction 里。
        risk: isWriteLabel(label(el)) ? 'write' : 'read'
      }
      if (tag === 'input' || tag === 'textarea') {
        item.type = type || 'text'
        item.value = el.value == null ? '' : String(el.value).slice(0, 200)
        item.required = !!el.required
        item.disabled = !!el.disabled
      } else if (tag === 'select') {
        item.value = el.value
        item.options = []
        for (var j = 0; j < el.options.length && j < 50; j++) item.options.push(el.options[j].value)
        item.disabled = !!el.disabled
      } else {
        item.disabled = !!el.disabled
        item.href = tag === 'a' ? el.getAttribute('href') : undefined
      }
      items.push(item)
      if (items.length >= 200) break
    }
    var text = (root.innerText || root.textContent || '').replace(/\s+/g, ' ').trim()
    return {
      page: PAGE_TOKEN,
      title: document.title,
      url: location.href,
      scope: root === document.body ? 'page' : 'dialog',
      text: text.slice(0, 3000),
      elements: items
    }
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

  function runAction(action, confirmed) {
    var el = index.get(action.id)
    if (!el || !el.isConnected) {
      throw new Error('编号 ' + action.id + ' 已失效:页面可能已变化,请重新读取页面')
    }
    var writeRisk = isWriteLabel(label(el))
    if (action.action === 'click' && writeRisk && confirmed !== true) {
      throw new Error('「' + label(el) + '」是写入操作,需要使用者确认后才能执行')
    }
    switch (action.action) {
      case 'click':
        clickEl(el)
        return '已点击「' + label(el) + '」'
      case 'fill':
        if (el.tagName !== 'INPUT' && el.tagName !== 'TEXTAREA') throw new Error('编号 ' + action.id + ' 不是输入框')
        setValue(el, action.value == null ? '' : String(action.value))
        return '已填写「' + label(el) + '」'
      case 'select':
        if (el.tagName !== 'SELECT') throw new Error('编号 ' + action.id + ' 不是下拉框')
        el.value = action.value
        el.dispatchEvent(new Event('change', { bubbles: true }))
        return '已选择「' + label(el) + '」=' + action.value
      case 'check':
      case 'uncheck': {
        if (el.tagName !== 'INPUT') throw new Error('编号 ' + action.id + ' 不是勾选框')
        var want = action.action === 'check'
        if (el.checked !== want) clickEl(el)
        return (want ? '已勾选「' : '已取消「') + label(el) + '」'
      }
      case 'press':
        el.focus({ preventScroll: true })
        el.dispatchEvent(new KeyboardEvent('keydown', { key: action.value || 'Enter', bubbles: true }))
        el.dispatchEvent(new KeyboardEvent('keyup', { key: action.value || 'Enter', bubbles: true }))
        return '已在「' + label(el) + '」按 ' + (action.value || 'Enter')
      case 'scroll':
        window.scrollBy(0, Number(action.value) || 400)
        return '已滚动页面'
      default:
        throw new Error('不支持的动作:' + action.action)
    }
  }

  function operateApp(args) {
    args = args || {}
    var actions = Array.isArray(args.actions) ? args.actions : []
    if (!actions.length) throw new Error('actions 不能为空')
    var results = []
    for (var i = 0; i < actions.length; i++) {
      var a = actions[i] || {}
      try {
        results.push({ step: i + 1, ok: true, note: runAction(a, args.confirmed) })
      } catch (e) {
        results.push({ step: i + 1, ok: false, note: e.message })
        // 一步失败就停:后面的动作多半依赖前一步,硬着头皮做容易误操作
        break
      }
    }
    // 操作后重新读页面:模型据此判断结果,而不是靠推测
    return { results: results, page: readApp() }
  }

  window.addEventListener('message', function (event) {
    var data = event.data || {}
    if (data.type !== 'agenthub-app:tool-request') return
    var callId = data.callId
    function reply(ok, payload) {
      var msg = { type: 'agenthub-app:tool-result', callId: callId, ok: ok }
      if (ok) msg.data = payload
      else msg.error = payload
      // 回给请求方:宿主 iframe 的父窗口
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
