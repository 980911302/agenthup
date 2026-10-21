import { reactive, ref } from 'vue'
import { getCloudboxActivity } from '../api/cloudbox'

/** 动作流轮询间隔:纯内存端点,问得勤一点光标才跟得上 agent */
const POLL_MS = 700
/** 旧版云节点没有动作流端点(404):隔半分钟再探一次,节点升级后自动恢复 */
const POLL_UNSUPPORTED_MS = 30000
/** 网络错误/云节点重启:退到 3 秒,别在它起不来的时候每 0.7 秒打一次 */
const POLL_ERROR_MS = 3000
/** 一次拿到很多条(面板刚从暂停/后台回来)只演最后几条,不把积压重放一遍 */
const MAX_BACKLOG = 3
/** 打开面板时,agent 最后一个动作在这个时间内,就把光标摆回它停的位置 */
const RESTORE_WITHIN_MS = 60000
/** agent 这么久没动静,光标淡出 */
const CURSOR_IDLE_MS = 12000
/** 标签显示时长(从最后一个动作算起) */
const LABEL_MS = 3200

const RIPPLE_MS = 700
const CHIP_MS = 1300

const KEY_NAMES = {
  enter: '回车', return: '回车', escape: 'Esc', esc: 'Esc', tab: 'Tab', space: '空格',
  backspace: '退格', delete: 'Del', home: 'Home', end: 'End', pageup: 'PgUp', pagedown: 'PgDn',
  arrowup: '↑', up: '↑', arrowdown: '↓', down: '↓', arrowleft: '←', left: '←', arrowright: '→', right: '→',
  control: 'Ctrl', ctrl: 'Ctrl', alt: 'Alt', shift: 'Shift', meta: '⌘', cmd: '⌘', super: '⌘'
}

/** Control+a / ctrl+l / Return → 「Ctrl + A」「Ctrl + L」「回车」:CDP 与 xdotool 两种写法都认 */
export function keyLabel(spec) {
  return String(spec || '')
    .split('+')
    .map(part => part.trim())
    .filter(Boolean)
    .map(part => KEY_NAMES[part.toLowerCase()] || (part.length === 1 ? part.toUpperCase() : part))
    .join(' + ')
}

function hostOf(url) {
  try {
    return new URL(url).host || url
  } catch {
    return url || ''
  }
}

/** 一条动作在面板标签上的说法 */
export function describeAction(action) {
  switch (action.type) {
    case 'click':
      return (action.button === 'right' ? '右键点击' : '点击') + (action.label ? ` · ${action.label}` : '')
    case 'fill':
      return `输入 ${action.chars || 0} 个字` + (action.submitted ? '并提交' : '')
    case 'type':
      return `键入 ${action.chars || 0} 个字`
    case 'key':
      return `按键 · ${keyLabel(action.key)}`
    case 'scroll':
      if (action.dy) return action.dy > 0 ? '向下滚动' : '向上滚动'
      return action.dx > 0 ? '向右滚动' : '向左滚动'
    case 'navigate':
      return `打开 · ${hostOf(action.url)}`
    case 'read':
      return '读取页面内容'
    case 'screenshot':
      return '截图'
    case 'wait':
      return action.label ? `等待元素 · ${action.label}` : '等待页面'
    default:
      return action.type || ''
  }
}

const reduceMotion = typeof window !== 'undefined'
  && window.matchMedia?.('(prefers-reduced-motion: reduce)')?.matches

const sleep = ms => new Promise(resolve => setTimeout(resolve, ms))
/**
 * 两帧之后:让「起点」先渲染出来,再改终点,CSS transition 才有东西可过渡。
 * 带 80ms 兜底:窗口被遮住/最小化时 rAF 可能停摆而 document.hidden 仍是 false,
 * 只等 rAF 的话整条回放队列会卡死在这里。
 */
const nextPaint = () => Promise.race([
  new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))),
  sleep(80)
])
const clampPct = value => Math.max(0, Math.min(100, value))

/**
 * 「云电脑」面板的动画层:把 agent 的动作流演成「光标移过去 → 按下 → 出效果」,
 * 外加人自己点击时的涟漪。
 *
 * <p>为什么要演:画面是隔一会儿才换一张的截图,两张之间 agent 点了哪儿,图上看不出来,
 * 人只会觉得「画面自己跳了」。先在旧画面上把动作演一遍、再换新画面,因果才看得清。
 *
 * <p>坐标统一用<b>百分比</b>(相对画面):面板被拖宽拖窄时,光标和涟漪跟着画面一起缩放,
 * 不用监听尺寸重算。
 *
 * @param {object} options
 * @param {() => string} options.source 面板当前看的哪一路画面(browser | desktop)
 * @param {() => {width: number, height: number}} options.space 这一路画面的坐标空间(视口/屏幕像素)
 * @param {() => boolean} options.active 面板可见、没暂停、页面在前台 —— 不满足就不轮询
 * @param {(action: object) => void} [options.onAction] 开始演一条动作(面板借此加快刷帧、先压住新帧)
 * @param {(action: object) => void} [options.onLand] 动作「落下」的那一刻(面板借此立刻取新帧看结果)
 */
export function useCloudboxActivity({ source, space, active, onAction, onLand }) {
  const cursor = reactive({ visible: false, x: 50, y: 50, moveMs: 0, pressing: false })
  /** 一次性效果:涟漪 / 气泡 / 滚动箭头 / 闪光 / 扫描线,到点自动移除 */
  const effects = ref([])
  /** 顶部标签:agent 正在干什么;elsewhere=动作发生在另一路画面上 */
  const label = ref(null)
  /** 云节点是否支持动作流(旧版没有该端点) */
  const supported = ref(true)

  let stopped = true
  let pollTimer = null
  let polling = false
  let stream = null
  let after = null
  let queue = []
  let playing = false
  /** 换画面/停止时 +1:正在演的那条在下一个 await 之后发现代数变了就收手 */
  let generation = 0
  let effectSeq = 0
  let hideTimer = null
  let labelTimer = null
  let pressTimer = null
  const effectTimers = new Set()

  // ---------------------------------------------------------------- 轮询

  function start() {
    stopped = false
    if (!pollTimer && !polling) void poll()
  }

  function stop() {
    stopped = true
    if (pollTimer) clearTimeout(pollTimer)
    pollTimer = null
    queue = []
    generation++
  }

  async function poll() {
    pollTimer = null
    if (stopped || !active()) return
    polling = true
    let delay = POLL_MS
    try {
      const page = await getCloudboxActivity(after == null ? undefined : after)
      supported.value = true
      if (after == null || page.stream !== stream || page.seq < after) {
        // 首次同步,或云节点重启(seq 从 0 重来):只对齐游标,不重演历史
        const firstSync = after == null
        stream = page.stream
        after = page.seq
        if (firstSync) restoreCursor(page)
      } else {
        after = page.seq
        enqueue(page.actions || [])
      }
    } catch (e) {
      if (e?.status === 404) {
        supported.value = false
        delay = POLL_UNSUPPORTED_MS
      } else {
        delay = POLL_ERROR_MS
      }
    } finally {
      polling = false
    }
    if (!stopped && active()) pollTimer = setTimeout(poll, delay)
  }

  /** 刚打开面板:agent 不久前还在这路画面上动过,就把光标摆回它停下的位置(不演动画) */
  function restoreCursor(page) {
    const last = page.actions?.[page.actions.length - 1]
    if (!last || last.source !== source()) return
    if (Number(page.now) - Number(last.at) > RESTORE_WITHIN_MS) return
    const point = toPercent(last)
    if (!point) return
    cursor.moveMs = 0
    cursor.x = point.x
    cursor.y = point.y
    cursor.visible = true
    scheduleHide()
  }

  // ---------------------------------------------------------------- 回放

  function enqueue(actions) {
    if (!actions.length) return
    queue.push(...actions)
    if (queue.length > MAX_BACKLOG) queue = queue.slice(-MAX_BACKLOG)
    if (!playing) void drain()
  }

  async function drain() {
    playing = true
    try {
      while (queue.length && !stopped) {
        const gen = generation
        await play(queue.shift(), gen)
      }
    } finally {
      playing = false
    }
  }

  async function play(action, gen) {
    onAction?.(action)
    const here = action.source === source()
    showLabel(action, here)
    if (!here) {
      // 动作发生在另一路画面上:这边画不出落点,只亮标签(标签里给「切过去看」)
      onLand?.(action)
      await sleep(250)
      return
    }
    const point = toPercent(action)
    switch (action.type) {
      case 'click':
      case 'fill': {
        if (point) {
          await moveTo(point)
          if (gen !== generation) return
          press(point, action.button === 'right')
        }
        onLand?.(action)
        if (action.type === 'fill' && action.chars) {
          await sleep(240)
          if (gen !== generation) return
          chip(point || cursorPoint(), `⌨ ${action.chars} 字`)
        }
        await sleep(380)
        break
      }
      case 'type':
        onLand?.(action)
        chip(cursorPoint(), `⌨ ${action.chars || 0} 字`)
        await sleep(600)
        break
      case 'key':
        onLand?.(action)
        chip(cursorPoint(), keyLabel(action.key), 'key')
        await sleep(450)
        break
      case 'scroll': {
        onLand?.(action)
        const at = point || { x: 50, y: 50 }
        const dir = action.dy ? (action.dy > 0 ? 'down' : 'up') : (action.dx > 0 ? 'right' : 'left')
        spawn({ kind: 'scroll', x: at.x, y: at.y, dir }, 900)
        await sleep(450)
        break
      }
      case 'navigate':
        spawn({ kind: 'sweep' }, 1500)
        await sleep(300)
        break
      case 'read':
        spawn({ kind: 'scan' }, 1400)
        await sleep(300)
        break
      case 'screenshot':
        spawn({ kind: 'flash' }, 650)
        onLand?.(action)
        await sleep(250)
        break
      default:
        await sleep(150)
    }
    scheduleHide()
  }

  async function moveTo(point) {
    if (reduceMotion) {
      cursor.moveMs = 0
      cursor.x = point.x
      cursor.y = point.y
      cursor.visible = true
      return
    }
    if (!cursor.visible) {
      // 首次出现:从目标右下方一点淡入着滑过去,不凭空闪现在落点上
      cursor.moveMs = 0
      cursor.x = clampPct(point.x + 7)
      cursor.y = clampPct(point.y + 10)
      cursor.visible = true
      await nextPaint()
      await glide(point, 420)
      return
    }
    // 距离越远走得越久,但封顶 —— 光标慢吞吞地爬过整屏,比不演还难受
    const distance = Math.hypot(point.x - cursor.x, point.y - cursor.y)
    if (distance < 0.5) return
    await glide(point, Math.round(Math.min(720, Math.max(260, 240 + distance * 9))))
  }

  async function glide(point, ms) {
    cursor.moveMs = ms
    cursor.x = point.x
    cursor.y = point.y
    await sleep(ms)
  }

  function press(point, right = false) {
    cursor.pressing = true
    if (pressTimer) clearTimeout(pressTimer)
    pressTimer = setTimeout(() => { cursor.pressing = false }, 170)
    spawn({ kind: 'ripple', x: point.x, y: point.y, agent: true, right }, RIPPLE_MS)
  }

  /**
   * 光标旁的小气泡:输入了几个字 / 按了什么键。默认在光标右上方(右下方是「智能体」名牌);
   * 靠右边缘翻到左侧、靠顶边翻到名牌下方,免得被裁掉或压住顶部标签。
   */
  function chip(point, text, tone = 'type') {
    spawn({ kind: 'chip', x: point.x, y: point.y, text, tone, flip: point.x > 68, low: point.y < 14 }, CHIP_MS)
  }

  function cursorPoint() {
    return cursor.visible ? { x: cursor.x, y: cursor.y } : { x: 50, y: 50 }
  }

  // ---------------------------------------------------------------- 效果与标签

  function spawn(effect, ttl) {
    const item = { ...effect, id: ++effectSeq }
    effects.value.push(item)
    const timer = setTimeout(() => {
      effectTimers.delete(timer)
      effects.value = effects.value.filter(e => e.id !== item.id)
    }, ttl)
    effectTimers.add(timer)
  }

  /** 人自己在画面上按下:就地一圈涟漪(百分比坐标) */
  function pulse(x, y) {
    spawn({ kind: 'ripple', x, y, agent: false }, RIPPLE_MS)
  }

  function showLabel(action, here) {
    label.value = {
      id: action.seq,
      text: describeAction(action),
      source: action.source,
      elsewhere: !here
    }
    if (labelTimer) clearTimeout(labelTimer)
    labelTimer = setTimeout(() => { label.value = null }, LABEL_MS)
  }

  function scheduleHide() {
    if (hideTimer) clearTimeout(hideTimer)
    hideTimer = setTimeout(() => { cursor.visible = false }, CURSOR_IDLE_MS)
  }

  function toPercent(action) {
    if (!Number.isFinite(action?.x) || !Number.isFinite(action?.y)) return null
    const { width, height } = space() || {}
    if (!width || !height) return null
    return { x: clampPct((action.x / width) * 100), y: clampPct((action.y / height) * 100) }
  }

  /** 换了画面来源:旧画面上的光标、效果都不再对得上,清掉;游标保留,不重演 */
  function reset() {
    generation++
    queue = []
    cursor.visible = false
    cursor.pressing = false
    label.value = null
    effectTimers.forEach(clearTimeout)
    effectTimers.clear()
    effects.value = []
  }

  function dispose() {
    stop()
    reset()
    ;[hideTimer, labelTimer, pressTimer].forEach(timer => timer && clearTimeout(timer))
  }

  return { cursor, effects, label, supported, start, stop, reset, pulse, dispose }
}
