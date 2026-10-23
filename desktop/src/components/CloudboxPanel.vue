<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { cloudboxScreenUrl, getCloudboxState, getCloudboxSystem, sendCloudboxInput } from '../api/cloudbox'
import { useCloudboxActivity } from '../composables/useCloudboxActivity'
import { useCloudboxStream } from '../composables/useCloudboxStream'

/**
 * 右侧栏「云电脑」面板:看云端那台机器在干什么,并且能直接上手操作。
 *
 * 与「应用预览」「工作区」互斥共用同一条侧栏(见 ChatView 的 rightDock)。
 *
 * 三个刷新节奏分开:
 *   - 画面:浏览器档优先走实时流(云节点 screencast 推帧,见 useCloudboxStream);流不可用时
 *     (旧节点、离线、断线重连中)以及桌面档,轮询 /live/screen:平时 2 秒一张,有人操作或
 *     agent 有动作后的几秒内加快到「上一张回来就取下一张」。
 *     轮询为什么快不起来:每张都是一次请求往返 + 截图 + 空闲后的 TCP 慢启动,ZeroTier 上一张约 1 秒;
 *     推流的连接一直有数据,这几样都省了;
 *   - 状态 5 秒一次(在线/URL/标题),变化没那么快,没必要每帧都打;
 *   - agent 动作流 0.7 秒一次(纯内存端点),驱动画面上的光标动画,见 useCloudboxActivity。
 * 面板不可见、暂停或页面在后台时全部停下 —— 没人看还每 2 秒截一张,云节点 CPU 白烧。
 *
 * 交互的坐标换算在前端做:云节点只知道视口是 1280x800,不知道面板把画面缩成了多大。
 * 所以每次点击都要按画面盒子的实际显示尺寸折算,否则窄侧栏里点哪儿都偏。
 */
const props = defineProps({
  visible: { type: Boolean, default: false }
})
const emit = defineEmits(['close'])

const FRAME_IDLE_MS = 2000
/** 活跃期:上一帧回来后隔这么久就取下一帧(不并发,所以实际帧率受链路往返限制) */
const FRAME_ACTIVE_MS = 300
/** 最近一次操作(人或 agent)之后多久内算活跃 */
const ACTIVE_WINDOW_MS = 6000
const STATE_MS = 5000
/**
 * 页面切到后台多久才断开实时流:Cmd+Tab 看一眼别的窗口就回来,不值得断开重连
 * (重连要一个往返才出画面)。轮询与动作流照旧一进后台就停。
 */
const HIDDEN_STREAM_GRACE_MS = 1500
/**
 * agent 光标滑过去最多 720ms:落下之前先别换新帧 —— 新帧里已经是点完的结果,
 * 提前换上就成了「页面先变、光标后到」,因果是反的。到点没落下(被打断)也自动放行。
 *
 * <p><b>只管轮询,实时流不压帧</b>:动作是 0.7 秒一次轮询来的,而流里这个动作的结果帧往往比
 * 动作本身先到(点击 → 重绘 → 推过来只要两三百毫秒)。那时再压帧换不回因果,只会在 agent
 * 最忙的时候让画面卡住。所以流模式接受实时顺序:画面永远是此刻,光标动画退成「事后标注」——
 * 告诉人 agent 刚点了哪儿,而不是预告它要点哪儿。
 */
const FRAME_HOLD_MAX_MS = 1000

/**
 * 画面来源:
 *   window  = 整个浏览器窗口(X11 区域截图 + xdotool)。**默认** —— 标签栏、地址栏、
 *             Chromium 自己的右键菜单都在画面里,右键就是真右键;
 *   browser = 只有网页内容(CDP screencast + Input.dispatchMouseEvent),最快,但浏览器
 *             自己的 UI 与原生菜单不在画面里;
 *   desktop = 整块屏幕(scrot + xdotool),给需要看整个桌面(别的窗口、原生弹窗)的场合。
 */
const source = ref('window')      // window | browser | desktop
const paused = ref(false)
/** document.hidden 的响应式镜像:实时流要跟着它断开/重连(后台标签页里没人看) */
const pageHidden = ref(typeof document !== 'undefined' && document.hidden)
/**
 * 控制开关。默认开:用户点开这个面板多半就是想自己操作。
 * 关掉后画面照常刷新、但鼠标键盘不再转发 —— 避免「只想看看」时误点,
 * 把 agent 正在跑的流程点乱。
 */
const controlling = ref(true)
const frameUrl = ref('')
/** 当前这张画面的像素尺寸:决定画面盒子的宽高比 */
const frameSize = ref(null)
const state = ref(null)
const stateError = ref('')
const frameFailed = ref(false)
const inputError = ref('')
/** 底栏的一次性提示(「已复制 12 个字」),和错误分开:错误优先 */
const notice = ref('')
const rootRef = ref(null)
const stageRef = ref(null)
const screenRef = ref(null)
/**
 * 全屏方式:native = 浏览器全屏(Fullscreen API);
 * window = 浏览器不让全屏(嵌在不允许全屏的容器里)时,退化为铺满整个窗口。
 */
const fullscreenMode = ref(null)

let frameTimer = null
let stateTimer = null
let inputErrorTimer = null
let noticeTimer = null
let frameLoading = false
let frameQueued = false
let lastActivityAt = 0
let holdFramesUntil = 0

const online = computed(() => {
  if (source.value === 'desktop') return !!state.value?.desktop?.enabled
  if (source.value === 'window') return !!state.value?.window?.enabled
  return !!state.value?.browser?.online
})

const statusText = computed(() => {
  if (stateError.value) return stateError.value
  if (inputError.value) return inputError.value
  if (notice.value) return notice.value
  if (!state.value) return '连接中…'
  if (source.value === 'desktop') {
    return state.value.desktop?.enabled
      ? `桌面 ${state.value.desktop.display}`
      : '该节点未启用桌面'
  }
  const b = state.value.browser || {}
  if (!b.online) return b.error || '云电脑离线'
  if (source.value === 'window') {
    const w = state.value.window || {}
    return w.enabled
      ? `${b.title || b.url || '已连接'} · 窗口 ${w.width}×${w.height}`
      : '找不到浏览器窗口'
  }
  return b.title || b.url || '已连接'
})

const pageUrl = computed(() => state.value?.browser?.url || '')

/**
 * 坐标基准:window 档是浏览器窗口的像素尺寸,browser 档是视口(1280x800),
 * desktop 档是整块屏。三者必须分开 —— 拿视口去套窗口/桌面,点右下角会偏出一大截。
 * 状态还没回来时用画面本身的像素尺寸兜底(截图是 1:1 像素)。
 */
const viewport = computed(() => {
  const frame = frameSize.value
  if (source.value === 'desktop') {
    const d = state.value?.desktop || {}
    return { width: d.width || frame?.width || 1024, height: d.height || frame?.height || 768 }
  }
  if (source.value === 'window') {
    const w = state.value?.window || {}
    return { width: w.width || frame?.width || 1280, height: w.height || frame?.height || 800 }
  }
  const b = state.value?.browser || {}
  return { width: b.width || frame?.width || 1280, height: b.height || frame?.height || 800 }
})

/** 画面盒子的宽高比恒等于截图本身,见 .cloudbox__screen */
const screenStyle = computed(() => {
  const size = frameSize.value || viewport.value
  return { '--cloudbox-ratio': (size.width / size.height).toFixed(4) }
})

const staleText = computed(() => stateError.value || '画面暂时取不到,正在重试…')

// ---------------------------------------------------------------- 动画层

const activity = useCloudboxActivity({
  source: () => source.value,
  space: () => viewport.value,
  active: () => props.visible && !paused.value && !document.hidden,
  onAction: () => {
    lastActivityAt = Date.now()
    // 实时流不压帧(见 FRAME_HOLD_MAX_MS):压了也换不回因果,只会让画面在 agent 最忙时卡住
    if (!streamLive.value) holdFramesUntil = Date.now() + FRAME_HOLD_MAX_MS
  },
  onLand: () => {
    holdFramesUntil = 0
    refreshSoon(150)
  }
})
const { cursor, effects, label: activityLabel } = activity

// ---------------------------------------------------------------- 实时流(浏览器档)

/**
 * 浏览器档优先走实时流;拉不到的时候(旧节点 404、离线 503、断线重连中)下面那套轮询照常顶上 ——
 * 两条路写的是同一个 frameUrl,画面盒子、点击换算、动画层都不用知道画面是怎么来的。
 * 桌面档(scrot)没有流,一直轮询。
 */
const stream = useCloudboxStream({ onFrame: onStreamFrame })
const streamLive = computed(() => source.value === 'browser' && stream.status.value === 'live')
/** 没人看(收起、暂停、后台、切到桌面档)就断开:云节点要等连接断了才停 screencast */
const streamWanted = computed(() => props.visible && !paused.value && !pageHidden.value
  && source.value === 'browser')

watch(streamWanted, wanted => (wanted ? stream.start() : stream.stop()), { immediate: true })

// 流断了(或还没连上就失败):轮询马上接上,别让画面停在断流那一刻干等下一个 2 秒
watch(streamLive, live => {
  if (!live) refreshSoon(0)
})

/** 解码赶不上来帧时只留最新一张:慢机器上宁可跳帧,也不越播越落后 */
let pendingStreamFrame = null
let presentingStreamFrame = false

function onStreamFrame(jpeg) {
  pendingStreamFrame = jpeg
  if (!presentingStreamFrame) void presentStreamFrames()
}

/** 解码完再换上(与轮询的预加载同理:直接换 src 会先白一下) */
async function presentStreamFrames() {
  presentingStreamFrame = true
  try {
    while (pendingStreamFrame) {
      const jpeg = pendingStreamFrame
      pendingStreamFrame = null
      const url = URL.createObjectURL(new Blob([jpeg], { type: 'image/jpeg' }))
      const image = new Image()
      image.src = url
      try {
        await image.decode()
      } catch {
        URL.revokeObjectURL(url)
        continue
      }
      // 解码途中流停了(暂停、切档):这张不要,画面停在停下的那一刻
      if (!streamLive.value) {
        URL.revokeObjectURL(url)
        continue
      }
      showFrame(url, { width: image.naturalWidth, height: image.naturalHeight })
    }
  } finally {
    presentingStreamFrame = false
  }
}

const cursorStyle = computed(() => ({
  left: cursor.x + '%',
  top: cursor.y + '%',
  transitionDuration: `${cursor.moveMs}ms, ${cursor.moveMs}ms, 220ms`
}))

function pointStyle(effect) {
  return { left: effect.x + '%', top: effect.y + '%' }
}

function labelPrefix(item) {
  if (!item?.elsewhere) return ''
  if (item.source === 'desktop') return '桌面 · '
  if (item.source === 'window') return '窗口 · '
  return '浏览器 · '
}

// ---------------------------------------------------------------- 画面

function frameDelay() {
  return Date.now() - lastActivityAt < ACTIVE_WINDOW_MS ? FRAME_ACTIVE_MS : FRAME_IDLE_MS
}

function scheduleFrame(delay = frameDelay()) {
  if (frameTimer) clearTimeout(frameTimer)
  frameTimer = setTimeout(tickFrame, Math.max(0, delay))
}

function tickFrame() {
  frameTimer = null
  // 暂停/后台时不排下一帧:恢复时由 watch(paused) / visibilitychange 重新拉起
  if (!props.visible || paused.value || document.hidden) return
  // 实时流在推:不轮询。流一断,watch(streamLive) 会把轮询重新拉起来
  if (streamLive.value) return
  const hold = holdFramesUntil - Date.now()
  if (hold > 0) {
    scheduleFrame(hold)
    return
  }
  loadFrame()
}

/**
 * 取一帧。同一时间只有一个请求在路上:活跃期刷得快,并发请求会乱序回来,
 * 旧帧盖掉新帧,看起来就是画面来回闪。
 */
function loadFrame() {
  if (frameLoading) {
    frameQueued = true
    return
  }
  frameLoading = true
  const src = source.value
  const url = cloudboxScreenUrl(src)
  // 预加载后再替换:直接换 <img> 的 src 会先清空再绘制,每换一张白一下,
  // 看起来像"页面在刷新"。预加载让旧帧一直显示到新帧解码完成。
  const next = new Image()
  next.onload = () => settleFrame(src, () => {
    showFrame(url, { width: next.naturalWidth, height: next.naturalHeight })
  })
  next.onerror = () => settleFrame(src, () => {
    // 不撤掉旧画面:偶发一张 503(Chromium 正忙)就整块换成占位,画面会一闪一闪
    frameFailed.value = true
    void refreshState()
  })
  next.src = url
}

function settleFrame(src, apply) {
  frameLoading = false
  // 加载途中切了来源:这张是另一路的画面,丢掉。
  // 加载途中流接上了:这张是流之前请求的,别拿它盖掉流里更新的画面
  if (src === source.value && !streamLive.value) apply()
  if (frameQueued) {
    frameQueued = false
    scheduleFrame(0)
    return
  }
  if (props.visible && !paused.value) scheduleFrame()
}

/** 尽快取一帧(操作之后看结果);正在取就排在它后面。流在推的时候结果自己会来 */
function refreshSoon(delay = 120) {
  if (streamLive.value) return
  if (frameLoading) {
    frameQueued = true
    return
  }
  scheduleFrame(delay)
}

/**
 * 「立即刷新」按钮:绕过调度直接取,暂停时也能手动点一下看最新一帧。
 * 流在推时改为重连一次 —— 画面看着卡住时,人能手动救一下。
 */
function refreshNow() {
  if (streamLive.value) stream.restart()
  else loadFrame()
  void refreshState()
}

/**
 * 换上一帧(轮询与流共用)。流的帧是 blob 地址,换下来就得回收 —— 十几帧一秒,
 * 不回收的话几分钟就攒下几百兆。
 */
function showFrame(url, size) {
  const previous = frameUrl.value
  frameUrl.value = url
  frameSize.value = size
  frameFailed.value = false
  revokeLater(previous, url)
}

function revokeLater(previous, current = '') {
  if (!previous || previous === current || !previous.startsWith('blob:')) return
  // 等 <img> 换到新地址之后再回收:Vue 还没打补丁的那一瞬,旧地址仍挂在 <img> 上
  void nextTick(() => URL.revokeObjectURL(previous))
}

function markActivity() {
  lastActivityAt = Date.now()
}

async function refreshState() {
  if (!props.visible) return
  try {
    state.value = await getCloudboxState()
    // 状态接口刚从失败恢复 = 节点回来了(重启、网络恢复):实时流别等退避(可能已退到半分钟),马上重连
    if (stateError.value && stream.status.value === 'retrying') stream.restart()
    stateError.value = ''
  } catch (e) {
    stateError.value = e?.message || '云电脑状态获取失败'
  }
}

function startLoops() {
  stopLoops()
  loadFrame()
  void refreshState()
  stateTimer = setInterval(() => {
    if (!paused.value && !document.hidden) void refreshState()
  }, STATE_MS)
  activity.start()
}

function stopLoops() {
  if (frameTimer) clearTimeout(frameTimer)
  if (stateTimer) clearInterval(stateTimer)
  frameTimer = null
  stateTimer = null
  activity.stop()
}

watch(() => props.visible, visible => {
  if (visible) startLoops()
  else stopLoops()
}, { immediate: true })

watch(paused, isPaused => {
  if (isPaused) {
    if (frameTimer) clearTimeout(frameTimer)
    frameTimer = null
    activity.stop()
    return
  }
  refreshSoon(0)
  void refreshState()
  activity.start()
})

watch(source, () => {
  // 另一路画面的宽高比和坐标系都不同:旧图、光标、涟漪一并清掉,等新的一帧
  frameFailed.value = false
  pendingStreamFrame = null
  revokeLater(frameUrl.value)
  frameUrl.value = ''
  frameSize.value = null
  activity.reset()
  refreshSoon(0)
})

/**
 * 旧版云节点没有「窗口」这一档(/live/state 里没有 window 字段):
 * 自动退回「页面」,别让人对着一块空画面。
 */
watch(
  () => (state.value && state.value.window ? !!state.value.window.enabled : null),
  available => {
    if (available === false && source.value === 'window') source.value = 'browser'
  }
)


let hiddenTimer = null

/** 从后台切回来:立刻补一帧,并把动作流拉起来(后台期间它们都停了);实时流跟着 pageHidden 走 */
function onVisibilityChange() {
  if (hiddenTimer) clearTimeout(hiddenTimer)
  hiddenTimer = null
  if (document.hidden) {
    hiddenTimer = setTimeout(() => {
      hiddenTimer = null
      pageHidden.value = true
    }, HIDDEN_STREAM_GRACE_MS)
  } else {
    pageHidden.value = false
  }
  if (document.hidden || !props.visible || paused.value) return
  refreshSoon(0)
  void refreshState()
  activity.start()
}

onMounted(() => {
  document.addEventListener('visibilitychange', onVisibilityChange)
  document.addEventListener('fullscreenchange', onFullscreenChange)
})

// ---------------------------------------------------------------- 输入转发

function flashError(message) {
  inputError.value = message
  if (inputErrorTimer) clearTimeout(inputErrorTimer)
  inputErrorTimer = setTimeout(() => { inputError.value = '' }, 4000)
}

function flashNotice(message) {
  notice.value = message
  if (noticeTimer) clearTimeout(noticeTimer)
  noticeTimer = setTimeout(() => { notice.value = '' }, 3000)
}

/**
 * 输入排成一条队按顺序发。按下、抬起各是一个请求,并发发出去可能乱序 —— 抬起先到,
 * 页面就以为键一直按着,之后一动鼠标全成了拖选;桌面档还要保证「先移过去」排在按下前面。
 */
let inputChain = Promise.resolve()

/**
 * @param payload 输入事件
 * @param options.quiet 失败时不在底栏报错(调用方自己处理,如右键探测旧版云节点)
 * @param options.track 算不算「一次操作」:算的话刷新一帧、把画面切到活跃期。
 *        悬停移动不算 —— 鼠标在画面上划过去不改变页面,不该让画面跟着抖,也不该
 *        让 agent 的动作被自己的手盖掉(见 FRAME_HOLD_MAX_MS)。
 * @returns 云节点的返回体;失败为 null —— 永不 reject,调用方可以直接 void
 */
function send(payload, { quiet = false, track = true } = {}) {
  if (!controlling.value || !online.value) return Promise.resolve(null)
  if (track) markActivity()
  // 带上 source:服务端据此决定走 CDP(浏览器)还是 xdotool(桌面)
  const body = { ...payload, source: source.value }
  const task = inputChain.then(() => sendCloudboxInput(body))
  inputChain = task.catch(() => {})
  return task.then(
    result => {
      if (track) refreshSoon()
      return result
    },
    e => {
      if (!quiet) flashError(e?.message || '操作未送达云电脑')
      return null
    }
  )
}

// ---------------------------------------------------------------- 悬停(没按下时的移动)

/**
 * 没按下时的移动也必须发给云电脑,否则页面「不是活的」。
 *
 * <p>不发的后果:CSS {@code :hover} 不触发、链接不变手型、悬停才展开的菜单永远出不来、
 * 输入框上不出现文字光标 —— 人看到的就是一张会动的图,鼠标在上面划,手感正是
 * 「在网页外面操作」。成熟实现都是每次移动都发,只在发送侧节流:
 * noVNC({@code rfb.js} 的 {@code _handleMouseMove},17ms 一次、定时器合并到最新位置)与
 * Guacamole({@code Mouse.js} 的 {@code mousemove} → {@code sendMouseState},按下与否都发)。
 *
 * <p>我们的链路是「一次移动一个 HTTP 往返」(ZeroTier 上百毫秒),60Hz 原样发只会越积越多,
 * 松手之后指针还在追刚才的位置。所以同一时刻只允许一个在途请求,期间只记最新位置,
 * 回来再补最新那一个 —— 中间的点本来就没人看得见。
 */
const HOVER_INTERVAL_MS = { browser: 50, window: 150, desktop: 150 }

let hoverTimer = null
let hoverInFlight = false
/** 在途期间的新位置:只留最新一个 */
let hoverPending = null
let lastHoverSentAt = 0
let lastHoverPoint = { x: -1, y: -1 }
/** 悬停连续失败(agent 正握着控制权、链路断了)时先停一会儿,别 20Hz 地撞同一个错误 */
let hoverBackoffUntil = 0
/**
 * 悬停这条路本身太慢(实测云节点上一次 mouseMoved 要 2~5 秒)时直接放弃一段时间。
 *
 * <p>两个原因:一是这么慢的跟随没有意义(指针每 5 秒跳一下,比不跟还乱);二是悬停与点击
 * 共用一条输入队列(顺序不能乱),一个在途 5 秒的悬停会把紧跟其后的点击一起堵住 ——
 * 本来只是"悬停不好用",不能变成"点击也不好用"。点击本身通常快得多(按下/抬起 0.4 秒),
 * 所以这个判断按悬停自己的往返算,不按点击算。
 */
const HOVER_MAX_RTT_MS = 800
let slowLinkUntil = 0

function hoverTo(event) {
  if (!controlling.value || !online.value || paused.value) return
  if (Date.now() < hoverBackoffUntil || Date.now() < slowLinkUntil) return
  if (!insideScreen(event)) {
    resetHover()
    return
  }
  const point = toViewport(event)
  if (!point) return
  if (point.x === lastHoverPoint.x && point.y === lastHoverPoint.y) return
  lastHoverPoint = point
  hoverPending = point
  if (hoverInFlight || hoverTimer) return
  // 桌面档每个事件都要 fork 一次 xdotool --sync,发太快是在给云节点添堵
  const gap = HOVER_INTERVAL_MS[source.value] ?? HOVER_INTERVAL_MS.browser
  hoverTimer = setTimeout(flushHover, Math.max(0, lastHoverSentAt + gap - Date.now()))
}

function flushHover() {
  hoverTimer = null
  if (!hoverPending || hoverInFlight) return
  const point = hoverPending
  hoverPending = null
  hoverInFlight = true
  lastHoverSentAt = Date.now()
  // buttons 0 + mousemove:与拖动走同一个类型,服务端按「没按着」派发 CDP mouseMoved。
  // 拖动只改 buttons 掩码,不多造一个类型 —— 旧版云节点也认。
  const startedAt = Date.now()
  void send(
    { type: 'mousemove', x: point.x, y: point.y, buttons: 0 },
    { track: false, quiet: true }
  )
    .then(result => {
      if (!result) hoverBackoffUntil = Date.now() + 1500
    })
    .finally(() => {
      // 慢到这种程度就别跟了:见 HOVER_MAX_RTT_MS(一分钟后自动再试,节点可能已经缓过来)
      if (Date.now() - startedAt > HOVER_MAX_RTT_MS) slowLinkUntil = Date.now() + 60_000
      hoverInFlight = false
      if (hoverPending && !hoverTimer) hoverTimer = setTimeout(flushHover, 0)
    })
  scheduleCursorProbe(point)
}

/**
 * 清掉还没发出去的悬停:按下/抬起要立刻生效。
 *
 * <p>顺序不能反 —— 一个「没按着」的移动落在 mousedown 之后,页面会当成松手,
 * 拖动、双击全都散架(输入队列是串行的,在途的那个本来就排在按下之前,不用管)。
 */
function resetHover() {
  cancelPendingHover()
  lastHoverPoint = { x: -1, y: -1 }
  if (cursorProbeTimer) clearTimeout(cursorProbeTimer)
  cursorProbeTimer = null
  stageCursor.value = ''
}

/** 只撤掉「还没发出去」的那个悬停,光标形状与探测不动(按下之后还要继续用) */
function cancelPendingHover() {
  if (hoverTimer) clearTimeout(hoverTimer)
  hoverTimer = null
  hoverPending = null
}

/**
 * 本机光标形状跟随云电脑页面(链接变手型、正文变竖线)。
 *
 * <p>截屏里没有鼠标指针(CDP screencast 不含光标,scrot 也没开 -p),所以「鼠标下面是什么」
 * 只能靠这个提示。Guacamole 是让服务端把光标图整张推下来,我们只需要形状 —— 问一次
 * 「这个点上的元素 cursor 是什么」就够,便宜得多。
 *
 * <p>只在指针停下来 120ms 后探一次:每移动一格就问一次,是拿一条 HTTP 往返换一个
 * 肉眼还没看清就已经过期的答案。
 */
const CURSOR_KEYWORDS = new Set([
  'auto', 'default', 'none', 'context-menu', 'help', 'pointer', 'progress', 'wait',
  'cell', 'crosshair', 'text', 'vertical-text', 'alias', 'copy', 'move', 'no-drop',
  'not-allowed', 'grab', 'grabbing', 'all-scroll', 'col-resize', 'row-resize',
  'n-resize', 'e-resize', 's-resize', 'w-resize', 'ne-resize', 'nw-resize',
  'se-resize', 'sw-resize', 'ew-resize', 'ns-resize', 'nesw-resize', 'nwse-resize',
  'zoom-in', 'zoom-out'
])

const stageCursor = ref('')
let cursorProbeTimer = null
/** 旧版云节点不认 cursor 类型:探一次就关掉,别每次悬停都换一条报错 */
let cursorProbeOff = false

function scheduleCursorProbe(point) {
  if (source.value !== 'browser' || cursorProbeOff || !controlling.value) return
  if (cursorProbeTimer) clearTimeout(cursorProbeTimer)
  cursorProbeTimer = setTimeout(() => {
    cursorProbeTimer = null
    void probeCursor(point)
  }, 120)
}

async function probeCursor(point) {
  if (cursorProbeOff || !controlling.value || !online.value || source.value !== 'browser') return
  try {
    const result = await sendCloudboxInput({
      type: 'cursor',
      x: point.x,
      y: point.y,
      source: source.value
    })
    // 只认关键字:页面可以写 cursor: url(远程地址),照搬等于替它去拉一张图
    const cursor = String(result?.cursor || '').trim().toLowerCase()
    stageCursor.value = CURSOR_KEYWORDS.has(cursor) ? cursor : ''
  } catch (e) {
    if (e?.status === 400 || e?.status === 404) cursorProbeOff = true
  }
}

// 关掉控制 / 暂停 / 切档:悬停立刻停,光标形状交回面板(否则会停在「手型」上不动)
watch([controlling, paused, source], () => resetHover())

/**
 * 画面盒子在屏幕上的位置。
 *
 * <p><b>必须用画面盒子,不是外层 stage</b>:stage 有 12px 内边距,画面在里面还按等比缩放
 * 居中。拿 stage 的 rect 去折算,等于把"容器的左上角"当成"图像的左上角",点哪儿都偏。
 * 画面盒子的宽高比恒等于截图(--cloudbox-ratio),盒子即图像可见区,线性折算即可。
 */
function screenBox() {
  const box = screenRef.value?.getBoundingClientRect()
  return box && box.width && box.height ? box : null
}

/** 屏幕坐标 → 云节点视口坐标;夹到视口范围内,避免边缘越界 */
function toViewport(event) {
  const box = screenBox()
  if (!box) return null
  const x = ((event.clientX - box.left) / box.width) * viewport.value.width
  const y = ((event.clientY - box.top) / box.height) * viewport.value.height
  return {
    x: Math.max(0, Math.min(viewport.value.width - 1, Math.round(x))),
    y: Math.max(0, Math.min(viewport.value.height - 1, Math.round(y)))
  }
}

/** 点在画面外的留白上不算点中了画面,直接忽略,免得把点击打到画面边角上 */
function insideScreen(event) {
  const box = screenBox()
  if (!box) return false
  return event.clientX >= box.left && event.clientX <= box.right
    && event.clientY >= box.top && event.clientY <= box.bottom
}

/**
 * 指针交互:按下/移动/抬起三段自己发,不再依赖浏览器合成的 click。
 *
 * 原因:合成 click 只覆盖「原地点击」。拖动(选中文字、拖滚动条、拖文件)需要
 * 真实的 press → move(带 buttons) → release 序列;双击需要第二次 press 带
 * clickCount=2,否则页面根本不发 dblclick。
 */
const DRAG_THRESHOLD = 3      // 超过这个像素位移就按拖动处理,不再当点击
const DOUBLE_CLICK_MS = 400   // 两次按下间隔在此之内且位置接近 → 双击
const MOVE_THROTTLE_MS = 40   // 拖动时的移动事件节流,避免每像素一个请求

let pointer = null
let lastClick = { x: 0, y: 0, t: 0 }
let lastMoveSentAt = 0

function onPointerDown(event) {
  if (!controlling.value) return
  // 只接管左键与右键;中键/侧键留给系统
  if (event.button !== 0 && event.button !== 2) return
  if (!insideScreen(event)) return
  const point = toViewport(event)
  if (!point) return

  // 排着的悬停先撤掉:一个 buttons=0 的移动落到 mousedown 之后,页面会当成松手
  cancelPendingHover()

  event.preventDefault()
  // preventScroll:聚焦不能顺手把侧栏滚一下,否则每次点击画面都会"跳"
  stageRef.value?.focus?.({ preventScroll: true })

  // 指针捕获:拖出画面边界时仍能收到 move/up,否则拖动会在边缘断掉
  stageRef.value?.setPointerCapture?.(event.pointerId)
  // 走 xdotool 的两档(window/desktop):按下落在「鼠标此刻所在处」,不先发一次移动,
  // 右键菜单会弹在鼠标上一次停的地方(任务栏上)。队列保证移动先到。
  if (source.value !== 'browser') void send({ type: 'move', x: point.x, y: point.y })

  const isDouble = event.button === 0
    && Date.now() - lastClick.t < DOUBLE_CLICK_MS
    && Math.abs(point.x - lastClick.x) <= 4
    && Math.abs(point.y - lastClick.y) <= 4

  pointer = {
    id: event.pointerId,
    button: event.button === 2 ? 'right' : 'left',
    startX: point.x,
    startY: point.y,
    lastX: point.x,
    lastY: point.y,
    clickCount: isDouble ? 2 : 1,
    dragging: false
  }
  lastMoveSentAt = 0
  void send({
    type: 'mousedown',
    x: point.x,
    y: point.y,
    button: pointer.button,
    clickCount: pointer.clickCount
  })
}

function onPointerMove(event) {
  if (!pointer || event.pointerId !== pointer.id) {
    // 没按下:位置照样要送,否则页面里的 :hover / 光标形状 / 悬停菜单全是死的(见 hoverTo)
    hoverTo(event)
    return
  }
  const point = toViewport(event)
  if (!point) return

  if (!pointer.dragging) {
    const dx = point.x - pointer.startX
    const dy = point.y - pointer.startY
    if (Math.hypot(dx, dy) > DRAG_THRESHOLD) pointer.dragging = true
  }
  pointer.lastX = point.x
  pointer.lastY = point.y
  if (!pointer.dragging) return

  const now = Date.now()
  if (now - lastMoveSentAt < MOVE_THROTTLE_MS) return
  lastMoveSentAt = now
  void send({
    type: 'mousemove',
    x: point.x,
    y: point.y,
    button: pointer.button,
    // buttons 是「按着哪些键」的掩码:左 1 / 右 2。少了它页面认为没按住,拖不动
    buttons: pointer.button === 'right' ? 2 : 1
  })
}

function onPointerUp(event) {
  if (!pointer || event.pointerId !== pointer.id) return
  cancelPendingHover()
  const point = toViewport(event) || { x: pointer.lastX, y: pointer.lastY }

  // 拖动收尾:先把最后一段位移送出去,再抬起 —— 否则拖放的落点是上一次节流的位置
  if (pointer.dragging) {
    void send({
      type: 'mousemove',
      x: point.x,
      y: point.y,
      button: pointer.button,
      buttons: pointer.button === 'right' ? 2 : 1
    })
  }
  void send({
    type: 'mouseup',
    x: point.x,
    y: point.y,
    button: pointer.button,
    clickCount: pointer.clickCount
  })

  // 拖过就不算点击:否则下一次按下会被误判成双击
  lastClick = pointer.dragging
    ? { x: 0, y: 0, t: 0 }
    : { x: point.x, y: point.y, t: Date.now() }

  stageRef.value?.releasePointerCapture?.(event.pointerId)
  pointer = null
}

function onStageContextMenu(event) {
  // 右键已在 pointerdown 里处理,这里只挡掉本机浏览器自己的菜单
  event.preventDefault()
}

/** 指针离开画面:悬停停掉,光标形状交回面板(拖拽中被捕获时不算离开) */
function onStagePointerLeave() {
  if (pointer) return
  resetHover()
}

// ---------------------------------------------------------------- 节点状态卡片

/**
 * 云主机自己的资源指标(CPU/内存/磁盘/负载/网速/在线时长),2 秒一刷。
 *
 * <p>只在这张卡片展开时轮询:没人看的时候每 2 秒打一次 /live/system,是白拿云节点的
 * CPU 换一个没人看的数字。
 */
const stats = ref(null)
const statsError = ref('')
const showStats = ref(false)
let statsTimer = null
let statsBusy = false

async function loadStats() {
  if (statsBusy) return
  statsBusy = true
  try {
    const data = await getCloudboxSystem()
    if (data?.supported === false) {
      statsError.value = '该节点不提供资源指标'
      stats.value = null
      stopStats()
    } else {
      stats.value = data
      statsError.value = ''
    }
  } catch (e) {
    // 旧版节点没有这个端点:直接说清楚,不反复重试
    statsError.value = e?.status === 404 ? '云节点版本较旧,没有状态接口' : (e?.message || '取不到节点状态')
    if (e?.status === 404) stopStats()
  } finally {
    statsBusy = false
  }
}

function startStats() {
  stopStats()
  void loadStats()
  statsTimer = setInterval(loadStats, 2000)
}

function stopStats() {
  if (statsTimer) clearInterval(statsTimer)
  statsTimer = null
}

watch(showStats, on => (on ? startStats() : stopStats()))

// 收起面板/页面切后台:停掉轮询,展开时由 showStats 的 watch 重新拉起
watch(() => props.visible, visible => {
  if (!visible) {
    showStats.value = false
    stopStats()
  }
})

/** 面板上的数字格式:字节、速率、时长都按人眼习惯折一下 */
function formatBytes(bytes) {
  if (bytes == null || Number.isNaN(bytes)) return '—'
  const units = ['B', 'KB', 'MB', 'GB', 'TB']
  let value = Number(bytes)
  let i = 0
  while (value >= 1024 && i < units.length - 1) {
    value /= 1024
    i += 1
  }
  return `${value >= 100 || i === 0 ? Math.round(value) : value.toFixed(2)} ${units[i]}`
}

function formatRate(bytesPerSec) {
  if (bytesPerSec == null) return '—'
  return `${formatBytes(bytesPerSec)}/s`
}

function formatDuration(seconds) {
  if (seconds == null) return '—'
  const total = Math.max(0, Math.floor(seconds))
  const days = Math.floor(total / 86400)
  const hours = Math.floor((total % 86400) / 3600)
  const minutes = Math.floor((total % 3600) / 60)
  if (days > 0) return `${days} 天 ${hours} 小时`
  if (hours > 0) return `${hours} 小时 ${minutes} 分钟`
  return `${Math.max(1, minutes)} 分钟`
}

function formatPercent(percent) {
  return percent == null ? '—' : `${percent.toFixed(2)}%`
}

function toggleStats() {
  showStats.value = !showStats.value
}

// ---------------------------------------------------------------- 全屏

/**
 * 全屏控制。优先用浏览器全屏,并锁定键盘:否则 Esc、⌘W 这类键先被浏览器拿走,
 * 发不到云电脑。锁定后单按 Esc 会转发,长按 Esc 才退出全屏(Chrome 会自己提示)。
 * 浏览器不让全屏(嵌在不允许全屏的容器里)时退化为铺满窗口。
 */
async function toggleFullscreen() {
  closeContextMenu()
  if (fullscreenMode.value === 'native') {
    await document.exitFullscreen?.().catch(() => {})
    return
  }
  if (fullscreenMode.value === 'window') {
    fullscreenMode.value = null
    return
  }
  // 有的内嵌 webview 对全屏请求既不允许也不拒绝,Promise 一直挂着 —— 不设时限的话
  // 按钮点了毫无反应。到点没进全屏就先铺满窗口;之后真进了全屏由 fullscreenchange 接管
  const entered = await Promise.race([
    rootRef.value.requestFullscreen().then(() => true, () => false),
    new Promise(resolve => setTimeout(() => resolve(false), 1200))
  ])
  if (entered && document.fullscreenElement === rootRef.value) onFullscreenChange()
  else fullscreenMode.value = 'window'
  stageRef.value?.focus?.({ preventScroll: true })
}

/** 进出浏览器全屏(含用户长按 Esc / F11 退出):同步按钮状态与键盘锁定 */
function onFullscreenChange() {
  if (document.fullscreenElement === rootRef.value) {
    if (fullscreenMode.value === 'native') return
    fullscreenMode.value = 'native'
    navigator.keyboard?.lock?.()?.catch?.(() => {})
    return
  }
  if (fullscreenMode.value === 'native') {
    fullscreenMode.value = null
    navigator.keyboard?.unlock?.()
  }
}

function onStageWheel(event) {
  if (!controlling.value) return
  event.preventDefault()
  const point = toViewport(event)
  void send({
    type: 'wheel',
    x: point?.x,
    y: point?.y,
    deltaX: Math.round(event.deltaX),
    deltaY: Math.round(event.deltaY)
  })
}

/** 浏览器按键 → cloudbox 认的写法(见 BrowserSession.KeyStroke) */
function keySpecOf(event) {
  const modifiers = []
  if (event.ctrlKey) modifiers.push('Control')
  if (event.altKey) modifiers.push('Alt')
  if (event.metaKey) modifiers.push('Meta')
  if (event.shiftKey) modifiers.push('Shift')
  return [...modifiers, event.key].join('+')
}

const NAMED_KEYS = new Set([
  'Enter', 'Tab', 'Escape', 'Backspace', 'Delete',
  'ArrowUp', 'ArrowDown', 'ArrowLeft', 'ArrowRight',
  'Home', 'End', 'PageUp', 'PageDown'
])

function onStageKeyDown(event) {
  if (!controlling.value) return
  // 输入法组合中(拼音的音节还没上屏):每个键都是 Process,不能发,否则会把拼音字母打进去
  if (event.isComposing || event.key === 'Process') return

  // 带修饰键的组合(含 Shift+Tab、Ctrl+A)整体交给 CDP 的按键通道
  if (event.ctrlKey || event.altKey || event.metaKey || (event.shiftKey && NAMED_KEYS.has(event.key))) {
    event.preventDefault()
    void send({ type: 'key', key: keySpecOf(event) })
    return
  }
  if (NAMED_KEYS.has(event.key)) {
    event.preventDefault()
    void send({ type: 'key', key: event.key })
    return
  }
  // 可打印字符:走 insertText,受控组件的行为与真人打字一致
  if (event.key.length === 1) {
    event.preventDefault()
    void send({ type: 'type', text: event.key })
  }
}

/**
 * 中文输入法:上屏结果只在 compositionend 里拿得到。
 *
 * <p>没有这一段,面板里用拼音打中文会一个字都出不来 —— keydown 全程是
 * {@code Process},真正的文字被输入法"吞"在了组合态里。
 */
function onStageCompositionEnd(event) {
  if (!controlling.value) return
  const text = event?.data
  if (text) void send({ type: 'type', text })
}

/** 粘贴同理:直接走 insertText,一次发整段,比逐字快也避免丢字 */
function onStagePaste(event) {
  if (!controlling.value) return
  event.preventDefault()
  const text = event.clipboardData?.getData('text')
  if (text) void send({ type: 'type', text })
}

onBeforeUnmount(() => {
  stopStats()
  document.removeEventListener('visibilitychange', onVisibilityChange)
  document.removeEventListener('fullscreenchange', onFullscreenChange)
  // 全屏中直接收起面板:不退出的话,浏览器会留着一个已经卸载的全屏元素
  if (document.fullscreenElement === rootRef.value) {
    navigator.keyboard?.unlock?.()
    void document.exitFullscreen?.().catch(() => {})
  }
  stopLoops()
  activity.dispose()
  // 卸载时 streamWanted 不一定来得及变:直接断开,云节点才会停 screencast
  stream.dispose()
  if (hiddenTimer) clearTimeout(hiddenTimer)
  pendingStreamFrame = null
  if (frameUrl.value.startsWith('blob:')) URL.revokeObjectURL(frameUrl.value)
  if (inputErrorTimer) clearTimeout(inputErrorTimer)
  if (noticeTimer) clearTimeout(noticeTimer)
})
</script>

<template>
  <aside
    ref="rootRef"
    class="cloudbox"
    :class="{ 'is-window-full': fullscreenMode === 'window' }"
    aria-label="云电脑"
  >
    <header class="cloudbox__header">
      <div class="cloudbox__title">
        <span class="cloudbox__dot" :class="{ 'is-on': online, 'is-busy': !state && !stateError }"></span>
        <strong>云电脑</strong>
        <span
          v-if="streamLive"
          class="cloudbox__live"
          title="实时画面:云电脑在推流。没有这个标时是轮询截图,画面会一顿一顿"
        >实时</span>
        <span v-if="controlling && online" class="cloudbox__badge"><i></i>控制中</span>
      </div>

      <div class="cloudbox__actions">
        <div class="cloudbox__seg" role="group" aria-label="画面来源">
          <button
            type="button"
            class="cloudbox__segbtn"
            :class="{ 'is-on': source === 'window' }"
            title="整个浏览器窗口:标签栏、地址栏、原生右键菜单都在画面里,右键就是真右键"
            @click="source = 'window'"
          >窗口</button>
          <button
            type="button"
            class="cloudbox__segbtn"
            :class="{ 'is-on': source === 'browser' }"
            title="只有网页内容(CDP):最快,但浏览器自己的界面与原生菜单不在画面里"
            @click="source = 'browser'"
          >页面</button>
          <button
            type="button"
            class="cloudbox__segbtn"
            :class="{ 'is-on': source === 'desktop' }"
            title="整块屏幕:要看别的窗口/原生弹窗时用"
            @click="source = 'desktop'"
          >桌面</button>
        </div>

        <button
          type="button"
          class="cloudbox__icon"
          :class="{ 'is-on': showStats }"
          title="节点状态:CPU / 内存 / 磁盘 / 负载 / 网速 / 在线时长"
          @click="toggleStats"
        >
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
            <path d="M4 19V5M4 19h16"/><path d="M8 16v-5M12 16V8M16 16v-3"/>
          </svg>
        </button>

        <button
          type="button"
          class="cloudbox__icon"
          :class="{ 'is-on': controlling }"
          :title="controlling ? '正在控制(点击/键盘会转发到云电脑)' : '只看不控(点击不会转发)'"
          @click="controlling = !controlling"
        >
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
            <path d="M4 3l7.5 17 2.4-6.6 6.6-2.4z"/>
          </svg>
        </button>

        <button
          type="button"
          class="cloudbox__icon"
          :title="paused ? '继续刷新' : '暂停刷新'"
          @click="paused = !paused"
        >
          <svg v-if="!paused" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round">
            <path d="M9 5v14M15 5v14"/>
          </svg>
          <svg v-else viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linejoin="round">
            <path d="M7 4.5v15l12-7.5z"/>
          </svg>
        </button>

        <button type="button" class="cloudbox__icon" title="立即刷新" @click="refreshNow">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
            <path d="M20 11a8 8 0 1 0-2.3 5.7"/><path d="M20 5v6h-6"/>
          </svg>
        </button>

        <button
          type="button"
          class="cloudbox__icon"
          :class="{ 'is-on': fullscreenMode }"
          :title="fullscreenMode ? '退出全屏' : '全屏控制'"
          @click="toggleFullscreen"
        >
          <svg v-if="!fullscreenMode" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
            <path d="M4 9V4h5M20 9V4h-5M4 15v5h5M20 15v5h-5"/>
          </svg>
          <svg v-else viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
            <path d="M9 4v5H4M15 4v5h5M9 20v-5H4M15 20v-5h5"/>
          </svg>
        </button>

        <button type="button" class="cloudbox__icon" title="收起" @click="emit('close')">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round">
            <path d="M6 6l12 12M18 6L6 18"/>
          </svg>
        </button>
      </div>
    </header>

    <!-- 节点状态卡片:只在展开时轮询 /live/system(见 loadStats) -->
    <Transition name="cloudbox-label">
      <div v-if="showStats" class="cloudbox__stats">
        <div class="cloudbox__stats-head">
          <strong>{{ stats?.host?.name || '云节点' }}</strong>
          <span class="cloudbox__stats-sub">{{ stats?.host?.platform || '' }}</span>
        </div>

        <p v-if="statsError" class="cloudbox__stats-error">{{ statsError }}</p>

        <template v-else-if="stats">
          <div class="cloudbox__stats-grid">
            <div class="cloudbox__stat">
              <span class="cloudbox__stat-label">CPU</span>
              <span class="cloudbox__stat-value">{{ formatPercent(stats.cpu?.percent) }}</span>
              <span class="cloudbox__stat-sub">{{ stats.cpu?.cores }} 核</span>
              <span class="cloudbox__bar"><i :style="{ width: Math.min(100, stats.cpu?.percent || 0) + '%' }"></i></span>
            </div>
            <div class="cloudbox__stat">
              <span class="cloudbox__stat-label">内存</span>
              <span class="cloudbox__stat-value">{{ formatPercent(stats.memory?.percent) }}</span>
              <span class="cloudbox__stat-sub">
                {{ formatBytes(stats.memory?.usedBytes) }} / {{ formatBytes(stats.memory?.totalBytes) }}
              </span>
              <span class="cloudbox__bar"><i :style="{ width: Math.min(100, stats.memory?.percent || 0) + '%' }"></i></span>
            </div>
            <div class="cloudbox__stat">
              <span class="cloudbox__stat-label">磁盘</span>
              <span class="cloudbox__stat-value">{{ formatPercent(stats.disk?.percent) }}</span>
              <span class="cloudbox__stat-sub">
                {{ formatBytes(stats.disk?.usedBytes) }} / {{ formatBytes(stats.disk?.totalBytes) }}
              </span>
              <span class="cloudbox__bar"><i :style="{ width: Math.min(100, stats.disk?.percent || 0) + '%' }"></i></span>
            </div>
            <div class="cloudbox__stat">
              <span class="cloudbox__stat-label">负载</span>
              <span class="cloudbox__stat-value">{{ stats.load?.one ?? '—' }}</span>
              <span class="cloudbox__stat-sub">
                {{ stats.load?.five ?? '—' }} / {{ stats.load?.fifteen ?? '—' }}
              </span>
            </div>
          </div>

          <div class="cloudbox__stats-net">
            <div class="cloudbox__stat">
              <span class="cloudbox__stat-label">↑ 上行</span>
              <span class="cloudbox__stat-value is-up">{{ formatRate(stats.network?.rxBytesPerSec) }}</span>
              <span class="cloudbox__stat-sub">出站 {{ formatBytes(stats.network?.rxBytesTotal) }}</span>
            </div>
            <div class="cloudbox__stat">
              <span class="cloudbox__stat-label">↓ 下行</span>
              <span class="cloudbox__stat-value is-down">{{ formatRate(stats.network?.txBytesPerSec) }}</span>
              <span class="cloudbox__stat-sub">入站 {{ formatBytes(stats.network?.txBytesTotal) }}</span>
            </div>
            <div class="cloudbox__stat">
              <span class="cloudbox__stat-label">在线</span>
              <span class="cloudbox__stat-value">{{ formatDuration(stats.host?.uptimeSeconds) }}</span>
            </div>
          </div>
        </template>

        <p v-else class="cloudbox__stats-error">正在取节点状态…</p>
      </div>
    </Transition>

    <div
      ref="stageRef"
      class="cloudbox__stage"
      :class="{ 'is-controlling': controlling && online }"
      :style="stageCursor ? { cursor: stageCursor } : null"
      tabindex="0"
      @pointerdown="onPointerDown"
      @pointermove="onPointerMove"
      @pointerup="onPointerUp"
      @pointercancel="onPointerUp"
      @pointerleave="onStagePointerLeave"
      @contextmenu="onStageContextMenu"
      @dragstart.prevent
      @wheel="onStageWheel"
      @keydown="onStageKeyDown"
      @compositionend="onStageCompositionEnd"
      @paste="onStagePaste"
    >
      <!--
        画面与占位必须是同一条 v-if/v-else:占位一旦和画面同时在场,flex 居中会把
        两者一起挤歪(画面左边越界、右边露出半截占位),点击时再一增一减就是"跳一下"。
        光标/涟漪等动效全在画面盒子里绝对定位,不参与 stage 的布局。
      -->
      <div
        v-if="frameUrl"
        ref="screenRef"
        class="cloudbox__screen"
        :class="{ 'is-stale': frameFailed }"
        :style="screenStyle"
      >
        <img class="cloudbox__frame" :src="frameUrl" alt="云电脑实时画面" draggable="false">

        <div class="cloudbox__fx" aria-hidden="true">
          <template v-for="fx in effects" :key="fx.id">
            <span
              v-if="fx.kind === 'ripple'"
              class="cloudbox__ripple"
              :class="{ 'is-agent': fx.agent, 'is-right': fx.right }"
              :style="pointStyle(fx)"
            ><i v-if="fx.agent"></i></span>
            <span
              v-else-if="fx.kind === 'chip'"
              class="cloudbox__chip"
              :class="[`is-${fx.tone}`, { 'is-flip': fx.flip, 'is-low': fx.low }]"
              :style="pointStyle(fx)"
            >{{ fx.text }}</span>
            <span
              v-else-if="fx.kind === 'scroll'"
              class="cloudbox__scroll"
              :class="`is-${fx.dir}`"
              :style="pointStyle(fx)"
            >
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round">
                <path class="cloudbox__scroll-a" d="M7 6.5l5 5 5-5"/>
                <path class="cloudbox__scroll-b" d="M7 12.5l5 5 5-5"/>
              </svg>
            </span>
            <span v-else :class="`cloudbox__${fx.kind}`"></span>
          </template>

          <div
            class="cloudbox__cursor"
            :class="{ 'is-visible': cursor.visible, 'is-pressing': cursor.pressing, 'is-flip': cursor.x > 82 }"
            :style="cursorStyle"
          >
            <svg class="cloudbox__cursor-arrow" viewBox="0 0 20 22">
              <path d="M3 2v15.6l4.2-3.9 2.9 6.3 2.9-1.3-2.8-6.2h5.8z"/>
            </svg>
            <span class="cloudbox__cursor-tag">智能体</span>
          </div>
        </div>

        <Transition name="cloudbox-label">
          <div v-if="activityLabel" class="cloudbox__label">
            <span class="cloudbox__label-dot"></span>
            <span class="cloudbox__label-text">{{ labelPrefix(activityLabel) }}{{ activityLabel.text }}</span>
            <button
              v-if="activityLabel.elsewhere"
              type="button"
              class="cloudbox__label-go"
              @pointerdown.stop
              @click.stop="source = activityLabel.source"
            >切过去看</button>
          </div>
        </Transition>

        <div v-if="frameFailed" class="cloudbox__stale">{{ staleText }}</div>
      </div>

      <div v-else class="cloudbox__placeholder">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
          <rect x="2.5" y="5" width="19" height="12" rx="2"/><path d="M8 21h8M12 17v4"/>
        </svg>
        <p>{{ frameFailed ? (stateError || '画面取不到,云电脑可能已离线') : '正在连接云电脑…' }}</p>
      </div>

    </div>

    <footer class="cloudbox__footer">
      <span class="cloudbox__status" :title="statusText">{{ statusText }}</span>
      <a
        v-if="pageUrl"
        class="cloudbox__url"
        :title="pageUrl"
        :href="pageUrl"
        target="_blank"
        rel="noreferrer"
      >{{ pageUrl }}</a>
    </footer>
  </aside>
</template>

<style scoped lang="scss">
.cloudbox {
  /* 人的点击用琥珀(与「控制中」同色),agent 用产品蓝:一眼分清是谁在动 */
  --cloudbox-human: 245, 158, 11;
  --cloudbox-agent: 37, 99, 235;

  position: relative;
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 0;
  background: var(--bg-elevated, #ffffff);

  /* 浏览器不让全屏时的退化:铺满整个窗口 */
  &.is-window-full {
    position: fixed;
    inset: 0;
    z-index: 3000;
  }
}

/* 全屏时面板本身要有实色底,否则透出浏览器 ::backdrop 的黑底 */
.cloudbox:fullscreen {
  background: var(--bg-elevated, #ffffff);
}

/* 高度 58px 与聊天区头部对齐 —— 两块并排容器底边要连成一条直线 */
.cloudbox__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 0 12px 0 16px;
  height: 58px;
  flex: 0 0 58px;
  border-bottom: 1px solid var(--accent-border, #e5eaf3);
}

.cloudbox__title {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
  font-size: 14px;
  color: var(--text, #172033);

  strong {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
}

.cloudbox__dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: var(--ai-gray3, #cbd5e1);
  flex: 0 0 8px;

  &.is-on { background: var(--ok, #10b981); }
  &.is-busy { animation: cloudbox-pulse 1.2s ease-in-out infinite; }
}

/* 「实时」:画面来自推流。退回轮询(旧节点、断线重连中)时它就消失,人能看出为什么画面变卡了 */
.cloudbox__live {
  flex: 0 0 auto;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 1px 7px 1px 6px;
  border-radius: 999px;
  font-size: 11px;
  font-weight: 600;
  line-height: 16px;
  color: var(--ok-text, #047857);
  background: var(--ok-weak, rgba(16, 185, 129, 0.12));

  &::before {
    content: '';
    width: 6px;
    height: 6px;
    border-radius: 50%;
    background: var(--ok, #10b981);
    animation: cloudbox-pulse 1.6s ease-in-out infinite;
  }

  @media (prefers-reduced-motion: reduce) {
    &::before { animation: none; }
  }
}

/* "控制中"必须一眼可见:人以为在点自己屏幕、实际点的是云电脑,是很容易出事的状态 */
.cloudbox__badge {
  flex: 0 0 auto;
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 1px 8px 1px 7px;
  border-radius: 999px;
  font-size: 11px;
  font-weight: 600;
  line-height: 16px;
  color: var(--warn-text, #b45309);
  background: var(--warn-weak, rgba(245, 158, 11, 0.1));
  box-shadow: inset 0 0 0 1px rgba(var(--cloudbox-human), .35);

  /* 呼吸点:和画面外圈的光环同一节奏 */
  i {
    width: 6px;
    height: 6px;
    border-radius: 50%;
    background: rgb(var(--cloudbox-human));
    animation: cloudbox-beacon 1.6s ease-out infinite;
  }
}

@keyframes cloudbox-beacon {
  0% { box-shadow: 0 0 0 0 rgba(var(--cloudbox-human), .6); }
  70%, 100% { box-shadow: 0 0 0 5px rgba(var(--cloudbox-human), 0); }
}

@keyframes cloudbox-pulse {
  0%, 100% { opacity: .35; }
  50% { opacity: 1; }
}

.cloudbox__actions {
  display: flex;
  align-items: center;
  gap: 4px;
}

.cloudbox__seg {
  display: inline-flex;
  padding: 2px;
  border-radius: 999px;
  background: var(--ai-fill-2, rgba(37, 99, 235, 0.05));
}

.cloudbox__segbtn {
  border: 0;
  background: transparent;
  padding: 3px 10px;
  border-radius: 999px;
  font-size: 12px;
  color: var(--text-secondary, #4b5d78);
  cursor: pointer;
  transition: background .15s, color .15s;

  &.is-on {
    background: var(--bg-raised, #ffffff);
    color: var(--text, #172033);
    box-shadow: 0 1px 2px rgba(15, 23, 42, .08);
  }
}

.cloudbox__icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 28px;
  height: 28px;
  border: 0;
  border-radius: 8px;
  background: transparent;
  color: var(--text-secondary, #4b5d78);
  cursor: pointer;

  svg { width: 16px; height: 16px; }
  &:hover { background: var(--ai-hover, rgba(37, 99, 235, 0.05)); color: var(--text, #172033); }
  &.is-on { background: var(--accent-weak, rgba(37, 99, 235, 0.10)); color: var(--accent, #2563eb); }
}

.cloudbox__stage {
  flex: 1;
  min-height: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  /* 16px 给控制中的外圈光环留位置(环 5px + 光晕),12px 时光晕会被 overflow 裁出直边 */
  padding: 16px;
  background: var(--bg-subtle, #f7faff);
  overflow: hidden;
  outline: none;
  position: relative;
  /* 画面盒子按「这块区域能给的宽和高」等比放到最大,见 .cloudbox__screen */
  container-type: size;
  /* 触摸/触控笔拖动时不要滚页面 —— 拖动是要发给云电脑的 */
  touch-action: none;

  /*
   * 光标:不再用十字。十字与「跟随云电脑页面」互斥 —— 悬停探测会按页面元素把这里换成
   * 手型/竖线/箭头(见 stageCursor),十字会把这份唯一的「鼠标下面是啥」线索盖掉。
   * 「正在控制」这件事交给那圈旋转的琥珀色光环,比换光标更显眼,也不挡页面语义。
   */
  &.is-controlling { cursor: default; }
  &.is-controlling:focus-visible { box-shadow: inset 0 0 0 2px var(--accent, #2563eb); }
}

/*
 * 画面盒子:宽高比恒等于截图本身(--cloudbox-ratio),宽取「容器宽」与「容器高 × 宽高比」
 * 的较小者 —— 横竖都放得下的最大尺寸。盒子即图像可见区,点击换算、光标与涟漪定位都以它为准。
 */
.cloudbox__screen {
  position: relative;
  flex: none;
  width: min(100cqw, 100cqh * var(--cloudbox-ratio, 1.6));
  aspect-ratio: var(--cloudbox-ratio, 1.6);
  border-radius: 8px;
  background: #ffffff;
  box-shadow:
    0 0 0 1px var(--ai-border-2, rgba(30, 64, 175, 0.12)),
    var(--shadow-soft, 0 4px 20px rgba(30, 64, 175, 0.06));

  /*
   * 控制中的外圈光环:一道琥珀色的光沿画面四周不停地转,外加一圈呼吸光晕。
   * 人以为在点自己的屏幕、实际点的是云电脑,是很容易出事的状态 —— 必须扫一眼就知道。
   * 颜色与头部「控制中」徽标、人手点击的涟漪同色。环只画在画面外 1~5px,不盖内容。
   */
  &::before {
    content: '';
    position: absolute;
    inset: -5px;
    padding: 3px;
    border-radius: 13px;
    background: conic-gradient(
      from var(--cloudbox-spin),
      rgba(var(--cloudbox-human), .35),
      rgb(var(--cloudbox-human)) 18%,
      rgba(var(--cloudbox-human), .35) 36%,
      rgba(var(--cloudbox-human), .35) 50%,
      rgb(var(--cloudbox-human)) 68%,
      rgba(var(--cloudbox-human), .35) 86%
    );
    /* 只留 padding 那一圈:内容区与整块做异或 */
    -webkit-mask: linear-gradient(#000 0 0) content-box, linear-gradient(#000 0 0);
    -webkit-mask-composite: xor;
    mask-composite: exclude;
    opacity: 0;
    transition: opacity .3s ease;
    pointer-events: none;
  }

  .is-controlling & {
    animation: cloudbox-glow 2.4s ease-in-out infinite;

    &::before {
      opacity: 1;
      animation: cloudbox-spin 3.2s linear infinite;
    }
  }
}

/* 注册成 <angle> 才能逐帧插值:未注册的自定义属性在动画里只会在两端之间跳变 */
@property --cloudbox-spin {
  syntax: '<angle>';
  inherits: false;
  initial-value: 0deg;
}

@keyframes cloudbox-spin {
  to { --cloudbox-spin: 360deg; }
}

@keyframes cloudbox-glow {
  0%, 100% {
    box-shadow:
      0 0 0 1px rgba(var(--cloudbox-human), .45),
      0 0 8px 1px rgba(var(--cloudbox-human), .22);
  }
  50% {
    box-shadow:
      0 0 0 1px rgba(var(--cloudbox-human), .8),
      0 0 12px 3px rgba(var(--cloudbox-human), .4);
  }
}

.cloudbox__frame {
  display: block;
  width: 100%;
  height: 100%;
  object-fit: contain;
  border-radius: inherit;
  /* 画面里的文字是像素,别让浏览器再平滑一次 */
  image-rendering: -webkit-optimize-contrast;
  /* 拖拽选取会拦截 mousedown,拖不到云电脑里去 */
  user-select: none;
  -webkit-user-drag: none;
  transition: filter .25s ease;

  .is-stale & { filter: saturate(.4) brightness(.94); }
}

/* 动效层:只画不拦,所有指针事件照常落到 stage 上转发给云电脑 */
.cloudbox__fx {
  position: absolute;
  inset: 0;
  pointer-events: none;
  border-radius: inherit;
}

/* ---- 点击涟漪:外圈扩散 + 中心落点。agent 的多一圈延迟的波纹,像声呐 */
.cloudbox__ripple {
  --c: var(--cloudbox-human);
  position: absolute;
  width: 0;
  height: 0;

  &::before,
  &::after,
  i {
    content: '';
    position: absolute;
    border-radius: 50%;
  }

  &::before,
  i {
    left: -22px;
    top: -22px;
    width: 44px;
    height: 44px;
    border: 2px solid rgba(var(--c), .9);
    background: rgba(var(--c), .14);
    animation: cloudbox-ring .62s cubic-bezier(.2, .8, .2, 1) forwards;
  }

  i { animation-delay: .12s; transform: scale(.2); opacity: 0; background: transparent; }

  &::after {
    left: -5px;
    top: -5px;
    width: 10px;
    height: 10px;
    background: rgba(var(--c), 1);
    box-shadow: 0 0 0 2.5px rgba(255, 255, 255, .9);
    animation: cloudbox-dot .62s ease-out forwards;
  }

  &.is-agent { --c: var(--cloudbox-agent); }
  &.is-right::after { border-radius: 3px; }
}

@keyframes cloudbox-ring {
  0% { transform: scale(.2); opacity: 1; }
  100% { transform: scale(1.6); opacity: 0; }
}

@keyframes cloudbox-dot {
  0% { transform: scale(.4); opacity: 0; }
  20% { transform: scale(1.15); opacity: 1; }
  60% { transform: scale(1); opacity: 1; }
  100% { transform: scale(.8); opacity: 0; }
}

/* ---- agent 光标:箭头尖落在 (left, top) 上,位移靠 left/top 的 transition */
.cloudbox__cursor {
  position: absolute;
  left: 50%;
  top: 50%;
  width: 0;
  height: 0;
  opacity: 0;
  z-index: 2;
  transition-property: left, top, opacity;
  transition-timing-function: cubic-bezier(.22, .8, .26, 1), cubic-bezier(.22, .8, .26, 1), ease;

  &.is-visible { opacity: 1; }
}

.cloudbox__cursor-arrow {
  position: absolute;
  left: -3px;
  top: -2px;
  width: 20px;
  height: 22px;
  overflow: visible;
  transform-origin: 3px 2px;
  transition: transform .14s ease;
  filter: drop-shadow(0 2px 3px rgba(15, 23, 42, .35));

  path {
    fill: rgb(var(--cloudbox-agent));
    stroke: #ffffff;
    stroke-width: 1.6;
    stroke-linejoin: round;
  }

  .is-pressing & { transform: scale(.8); }
}

.cloudbox__cursor-tag {
  position: absolute;
  left: 13px;
  top: 19px;
  padding: 1px 7px;
  border-radius: 999px;
  font-size: 11px;
  font-weight: 600;
  line-height: 16px;
  white-space: nowrap;
  color: #ffffff;
  background: rgb(var(--cloudbox-agent));
  box-shadow: 0 2px 6px rgba(15, 23, 42, .25);

  /* 贴着右边缘时翻到箭头左侧,免得被画面裁掉 */
  .is-flip & { left: auto; right: 6px; }
}

/* ---- 光标旁的小气泡:输入了几个字 / 按了什么键。放右上方 —— 右下方是「智能体」名牌 */
.cloudbox__chip {
  position: absolute;
  transform: translate(14px, calc(-100% - 8px));
  padding: 2px 8px;
  border-radius: 999px;
  font-size: 12px;
  font-weight: 600;
  line-height: 18px;
  white-space: nowrap;
  color: #ffffff;
  background: rgba(15, 23, 42, .82);
  box-shadow: 0 6px 16px rgba(15, 23, 42, .22);
  animation: cloudbox-chip 1.3s ease forwards;

  &.is-key {
    border-radius: 6px;
    color: #0f172a;
    background: #ffffff;
    border: 1px solid rgba(15, 23, 42, .2);
    border-bottom-width: 3px;
    font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  }

  &.is-flip { transform: translate(calc(-100% - 14px), calc(-100% - 8px)); }
  &.is-low { transform: translate(14px, 42px); }
  &.is-low.is-flip { transform: translate(calc(-100% - 14px), 42px); }
}

@keyframes cloudbox-chip {
  0% { opacity: 0; translate: 0 6px; }
  14% { opacity: 1; translate: 0 0; }
  78% { opacity: 1; translate: 0 0; }
  100% { opacity: 0; translate: 0 -6px; }
}

/* ---- 滚动:圆形底 + 两道人字纹依次亮起,方向靠整体旋转 */
.cloudbox__scroll {
  position: absolute;
  left: 50%;
  top: 50%;
  width: 44px;
  height: 44px;
  margin: -22px 0 0 -22px;
  display: grid;
  place-items: center;
  border-radius: 50%;
  color: #ffffff;
  background: rgba(15, 23, 42, .7);
  box-shadow: 0 6px 16px rgba(15, 23, 42, .22);
  animation: cloudbox-pop .9s ease forwards;

  svg { width: 22px; height: 22px; }
  &.is-up svg { rotate: 180deg; }
  &.is-left svg { rotate: 90deg; }
  &.is-right svg { rotate: -90deg; }
}

.cloudbox__scroll-a,
.cloudbox__scroll-b {
  opacity: .25;
  animation: cloudbox-chevron .45s ease-in-out 2;
}

.cloudbox__scroll-b { animation-delay: .12s; }

@keyframes cloudbox-chevron {
  0%, 100% { opacity: .25; }
  50% { opacity: 1; }
}

@keyframes cloudbox-pop {
  0% { opacity: 0; scale: .7; }
  15% { opacity: 1; scale: 1; }
  80% { opacity: 1; }
  100% { opacity: 0; scale: .9; }
}

/* ---- 导航:画面顶部一道扫过的进度光 */
.cloudbox__sweep {
  position: absolute;
  inset: 0;
  overflow: hidden;
  border-radius: inherit;

  &::before {
    content: '';
    position: absolute;
    top: 0;
    left: 0;
    width: 45%;
    height: 3px;
    background: linear-gradient(90deg, transparent, rgb(var(--cloudbox-agent)), transparent);
    animation: cloudbox-sweep 1.5s cubic-bezier(.45, 0, .2, 1) forwards;
  }
}

@keyframes cloudbox-sweep {
  0% { transform: translateX(-100%); opacity: 1; }
  85% { opacity: 1; }
  100% { transform: translateX(225%); opacity: 0; }
}

/* ---- 读页面:一道光带自上而下扫过 */
.cloudbox__scan {
  position: absolute;
  inset: 0;
  overflow: hidden;
  border-radius: inherit;

  &::before {
    content: '';
    position: absolute;
    left: 0;
    right: 0;
    height: 22%;
    top: -22%;
    background: linear-gradient(180deg, rgba(var(--cloudbox-agent), 0), rgba(var(--cloudbox-agent), .12) 80%, rgba(var(--cloudbox-agent), .4));
    border-bottom: 2px solid rgba(var(--cloudbox-agent), .75);
    animation: cloudbox-scan 1.4s cubic-bezier(.45, 0, .55, 1) forwards;
  }
}

@keyframes cloudbox-scan {
  0% { top: -22%; opacity: 0; }
  12% { opacity: 1; }
  88% { opacity: 1; }
  100% { top: 100%; opacity: 0; }
}

/* ---- 截图:快门一闪 */
.cloudbox__flash {
  position: absolute;
  inset: 0;
  border-radius: inherit;
  background: #ffffff;
  animation: cloudbox-flash .65s ease-out forwards;
}

@keyframes cloudbox-flash {
  0% { opacity: .75; }
  100% { opacity: 0; }
}

/* ---- 顶部标签:agent 此刻在干什么 */
.cloudbox__label {
  position: absolute;
  top: 10px;
  left: 50%;
  z-index: 3;
  max-width: calc(100% - 24px);
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 10px 4px 9px;
  border-radius: 999px;
  font-size: 12px;
  line-height: 18px;
  color: #ffffff;
  background: rgba(15, 23, 42, .78);
  box-shadow: 0 6px 18px rgba(15, 23, 42, .22);
  backdrop-filter: blur(6px);
  transform: translateX(-50%);
  /* 标签盖在画面上,不能把落在它上面的点击吃掉 */
  pointer-events: none;
}

.cloudbox__label-dot {
  flex: none;
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #60a5fa;
  animation: cloudbox-pulse 1.2s ease-in-out infinite;
}

.cloudbox__label-text {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.cloudbox__label-go {
  flex: none;
  border: 0;
  padding: 0 8px;
  border-radius: 999px;
  font-size: 11px;
  line-height: 18px;
  color: #ffffff;
  background: rgba(255, 255, 255, .16);
  cursor: pointer;
  pointer-events: auto;

  &:hover { background: rgba(255, 255, 255, .28); }
}

.cloudbox-label-enter-active,
.cloudbox-label-leave-active {
  transition: opacity .2s ease, transform .2s ease;
}

.cloudbox-label-enter-from,
.cloudbox-label-leave-to {
  opacity: 0;
  transform: translate(-50%, -6px);
}

/* ---- 取帧失败:保留上一帧(去色)+ 底部一句原因,而不是整块换成占位 */
.cloudbox__stale {
  position: absolute;
  left: 50%;
  bottom: 10px;
  z-index: 3;
  max-width: calc(100% - 24px);
  padding: 3px 10px;
  border-radius: 999px;
  font-size: 12px;
  line-height: 18px;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  color: var(--warn-text, #b45309);
  background: var(--bg-elevated, #ffffff);
  box-shadow: 0 4px 14px rgba(15, 23, 42, .14);
  transform: translateX(-50%);
  pointer-events: none;
}

/* ---- 节点状态卡片(头部「状态」按钮展开):贴着面板右上角盖在画面上 */
.cloudbox__stats {
  position: absolute;
  top: 46px;
  right: 12px;
  z-index: 6;
  width: 320px;
  max-width: calc(100% - 24px);
  padding: 12px 14px 10px;
  border-radius: 12px;
  background: var(--bg-raised, #ffffff);
  box-shadow:
    0 0 0 1px var(--ai-border-2, rgba(30, 64, 175, 0.12)),
    0 16px 40px -12px rgba(15, 23, 42, .28);
  font-size: 12px;
  color: var(--text, #172033);
}

.cloudbox__stats-head {
  display: flex;
  align-items: baseline;
  gap: 8px;
  padding-bottom: 8px;
  margin-bottom: 8px;
  border-bottom: 1px solid var(--divider, rgba(30, 64, 175, 0.08));

  strong { font-size: 13px; }
}

.cloudbox__stats-sub {
  font-size: 11px;
  color: var(--text-tertiary, #8291a8);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.cloudbox__stats-error {

  margin: 6px 0;
  color: var(--text-tertiary, #8291a8);
}

.cloudbox__stats-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 10px 14px;
}

.cloudbox__stats-net {
  display: grid;
  grid-template-columns: 1fr 1fr 1fr;
  gap: 10px 14px;
  margin-top: 10px;
  padding-top: 10px;
  border-top: 1px solid var(--divider, rgba(30, 64, 175, 0.08));
}

.cloudbox__stat {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.cloudbox__stat-label {
  font-size: 11px;
  color: var(--text-tertiary, #8291a8);
}

.cloudbox__stat-value {
  font-size: 15px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;

  &.is-up { color: #16a34a; }
  &.is-down { color: #d97706; }
}

.cloudbox__stat-sub {
  font-size: 11px;
  color: var(--text-tertiary, #8291a8);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.cloudbox__bar {
  display: block;
  height: 4px;
  margin-top: 4px;
  border-radius: 999px;
  background: var(--divider, rgba(30, 64, 175, 0.10));
  overflow: hidden;

  i {
    display: block;
    height: 100%;
    border-radius: inherit;
    background: var(--accent, #2563eb);
    transition: width .3s ease;
  }
}

.cloudbox__placeholder {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
  color: var(--text-tertiary, #8291a8);
  font-size: 13px;
  text-align: center;
  padding: 24px;

  svg { width: 34px; height: 34px; opacity: .6; }
  p { margin: 0; }
}

.cloudbox__footer {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 8px 16px 10px;
  border-top: 1px solid var(--accent-border, #e5eaf3);
  font-size: 12px;
  min-width: 0;
}

.cloudbox__status {
  color: var(--text-secondary, #4b5d78);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.cloudbox__url {
  color: var(--text-tertiary, #8291a8);
  text-decoration: none;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;

  &:hover { text-decoration: underline; }
}

/* 系统要求减少动效:光标直接落位,效果只淡入淡出不位移 */
@media (prefers-reduced-motion: reduce) {
  .cloudbox__cursor { transition-duration: 0ms, 0ms, 120ms !important; }
  .cloudbox__ripple::before,
  .cloudbox__ripple i,
  .cloudbox__sweep::before,
  .cloudbox__scan::before { animation: none; opacity: 0; }
  /* 控制中光环停转、不呼吸,但整圈常亮 —— 提示不能因为减少动效就没了 */
  .is-controlling .cloudbox__screen,
  .is-controlling .cloudbox__screen::before,
  .cloudbox__badge i { animation: none; }
  .is-controlling .cloudbox__screen { box-shadow: 0 0 0 1px rgba(var(--cloudbox-human), .8); }
  .is-controlling .cloudbox__screen::before { background: rgb(var(--cloudbox-human)); }
}
</style>
