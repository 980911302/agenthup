/**
 * 云电脑实时画面。
 *
 * 为什么不用 `api/request.js` 的 axios 实例:那个实例带 `baseURL=/dev-api`,
 * 会把 `/cloudbox/...` 拼成 `/dev-api/cloudbox/...` 打到后端去。这两个端点
 * 属于云节点、不经过后端,用原生 fetch 反而更直接。
 *
 * 开发态走 Vite 代理 `/cloudbox`(见 vite.config.js),同源、无 CORS;
 * 打包态默认走同源代理,内网开发也可用 VITE_CLOUDBOX_BASE 覆盖。
 */
const BASE = (import.meta.env?.VITE_CLOUDBOX_BASE || '/cloudbox').replace(/\/+$/, '')

/** 面板顶部状态:浏览器是否在线、当前页面、分辨率 */
export async function getCloudboxState() {
  const res = await fetch(`${BASE}/live/state`, {
    method: 'GET',
    headers: { Accept: 'application/json' },
    cache: 'no-store'
  })
  if (!res.ok) {
    throw new Error(`状态接口返回 HTTP ${res.status}`)
  }
  return res.json()
}

/**
 * 探测云电脑节点是否已配置并可达。
 *
 * 未配置时可能出现：前端 nginx 未配 /cloudbox/ 落入 SPA 回退(text/html)、
 * 代理目标未启动/不可达(404/502/503/504 或超时)。
 * 仅在规定时间内返回 200 JSON 且结构含 browser/window/desktop 字段时视为已配置。
 */
export async function probeCloudboxAvailable(timeoutMs = 2500) {
  const controller = typeof AbortController !== 'undefined' ? new AbortController() : null
  const timer = controller ? setTimeout(() => controller.abort(), timeoutMs) : null
  try {
    const res = await fetch(`${BASE}/live/state`, {
      method: 'GET',
      headers: { Accept: 'application/json' },
      cache: 'no-store',
      signal: controller?.signal
    })
    if (!res.ok) return false
    const contentType = res.headers.get('content-type') || ''
    if (!contentType.toLowerCase().includes('application/json')) return false
    const data = await res.json()
    return !!(data && typeof data === 'object' && ('browser' in data || 'window' in data || 'desktop' in data))
  } catch {
    return false
  } finally {
    if (timer) clearTimeout(timer)
  }
}

/**
 * agent 最近的动作(点击落点、按键、滚动、导航…),面板据此在画面上演光标动画。
 *
 * 失败时抛出的 Error 带 `status`:404 说明云节点还是没有这个端点的旧版本,
 * 面板据此降级成「只画人自己的点击」,而不是每秒报一次错。
 *
 * @param {number} [after] 已经演过的最后一条 seq;不传表示首次打开,只回最新一条
 * @returns {Promise<{stream: string, seq: number, now: number, actions: object[]}>}
 */
export async function getCloudboxActivity(after) {
  const query = after == null ? '' : `?after=${encodeURIComponent(after)}`
  const res = await fetch(`${BASE}/live/activity${query}`, {
    method: 'GET',
    headers: { Accept: 'application/json' },
    cache: 'no-store'
  })
  if (!res.ok) {
    const error = new Error(`动作流接口返回 HTTP ${res.status}`)
    error.status = res.status
    throw error
  }
  return res.json()
}

/**
 * 浏览器画面的实时流(MJPEG,multipart/x-mixed-replace),给 useCloudboxStream 用。
 *
 * 为什么用 fetch 自己切帧,而不是 <img src=流地址>:<img> 播流时,脚本拿不到状态码
 * (分不清旧节点的 404 和离线的 503)、不知道每帧何时到(Chrome 只在第一帧发一次 load,
 * 断流与静止看起来一模一样),换 src 也不保证连接真的断开 —— 而云节点要靠连接断开才停播。
 *
 * 失败时抛出的 Error 带 `status`:404 = 节点没有这个端点(旧版)或关了流 → 面板一直轮询、隔一阵再探;
 * 503 = 浏览器此刻不在线 / 观看人数满了 → 先轮询、退避重试。
 *
 * @param {AbortSignal} signal 暂停、切档、收起面板时 abort
 */
export async function openCloudboxStream(signal) {
  const res = await fetch(`${BASE}/live/stream`, {
    method: 'GET',
    cache: 'no-store',
    signal
  })
  if (!res.ok || !res.body) {
    let detail = `实时流接口返回 HTTP ${res.status}`
    try {
      const data = await res.json()
      if (data?.error) detail = data.error
    } catch {
      // 正文不是 JSON(旧节点的 404 页、代理错误页):保留状态码
    }
    const error = new Error(detail)
    error.status = res.status
    throw error
  }
  return res
}

/**
 * 一张画面的地址。
 *
 * 返回 URL 而不是把图取成 blob:让 <img> 自己加载,GIF 式轮询只需换 src,
 * 省一次内存拷贝,也不会因为组件卸载而泄漏 blob URL。
 */
export function cloudboxScreenUrl(source = 'browser') {
  // 时间戳破坏缓存 —— 实时画面被任何一层缓存住,面板看起来就是「卡住不动」
  return `${BASE}/live/screen?source=${encodeURIComponent(source)}&t=${Date.now()}`
}

/**
 * 把面板上的一次操作转给云电脑。
 *
 * `<img>` 上拿到的坐标是屏幕像素,这里不动它 —— 换算成视口像素是调用方的事
 * (只有面板知道自己把画面缩放到了多大)。
 *
 * @param {{type: string}} payload type: click | move | mousemove | wheel | key | type | cursor
 */
export async function sendCloudboxInput(payload) {
  const res = await fetch(`${BASE}/live/input`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(payload)
  })
  if (!res.ok) {
    // 503/500 时正文是 {"error": "..."} —— 把中文原因抛上去给面板显示
    let detail = `HTTP ${res.status}`
    try {
      const data = await res.json()
      if (data?.error) detail = data.error
    } catch {
      // 正文不是 JSON(代理挂了),保留状态码
    }
    const error = new Error(detail)
    // 带上状态码:面板据此区分「旧版节点不认这个类型(400)」与「一时没送到」
    error.status = res.status
    throw error
  }
  return res.json()
}

/**
 * 云主机自身的资源指标:CPU / 内存 / 磁盘 / 负载 / 网速 / 在线时长。
 *
 * 旧版云节点没有这个端点(404):调用方据此把「状态」按钮收起来,而不是每 2 秒报一次错。
 */
export async function getCloudboxSystem() {
  const res = await fetch(`${BASE}/live/system`, {
    method: 'GET',
    headers: { Accept: 'application/json' },
    cache: 'no-store'
  })
  if (!res.ok) {
    const error = new Error(`状态接口返回 HTTP ${res.status}`)
    error.status = res.status
    throw error
  }
  return res.json()
}
