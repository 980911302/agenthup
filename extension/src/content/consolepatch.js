// MAIN world console 探针:包装 console 与全局错误,经 postMessage 推给 ISOLATED 侧。
// 与 netpatch.js 同款模式:document_start 注入,尽早开始捕获;ISOLATED 加载完成后
// 发 hello,这里把启动前的缓冲一次性 flush 过去,避免丢早期日志。
if (!globalThis.__agenthubConsolePatch) {
  globalThis.__agenthubConsolePatch = true

  const buf = []
  const MAX = 300
  let streaming = false

  function emit(level, args) {
    try {
      const text = args.map((a) => {
        if (typeof a === 'string') return a
        if (a instanceof Error) return a.stack || (a.name + ': ' + a.message)
        try { return JSON.stringify(a) } catch (_) { return String(a) }
      }).join(' ').slice(0, 500)
      const entry = { ts: Date.now(), level, text }
      buf.push(entry)
      if (buf.length > MAX) buf.shift()
      if (streaming) {
        window.postMessage({ source: 'agenthub-console', type: 'entry', entry }, '*')
      }
    } catch (_) { /* 探针绝不影响页面 */ }
  }

  for (const level of ['log', 'info', 'warn', 'error', 'debug']) {
    const orig = typeof console[level] === 'function' ? console[level].bind(console) : null
    console[level] = (...args) => {
      emit(level, args)
      if (orig) orig(...args)
    }
  }
  window.addEventListener('error', (e) => {
    emit('error', [(e.message || 'script error') + (e.filename ? ' @ ' + e.filename + ':' + (e.lineno || '') : '')])
  })
  window.addEventListener('unhandledrejection', (e) => {
    const r = e.reason
    emit('error', ['unhandledrejection: ' + (r && r.message ? r.message : String(r))])
  })

  window.addEventListener('message', (event) => {
    if (event.source !== window) return
    const data = event.data
    if (!data || data.source !== 'agenthub-console' || data.type !== 'hello') return
    streaming = true
    const entries = buf.splice(0)
    if (entries.length) {
      window.postMessage({ source: 'agenthub-console', type: 'flush', entries }, '*')
    }
  })
}
