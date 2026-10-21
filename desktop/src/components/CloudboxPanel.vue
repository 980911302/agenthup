<script setup>
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { cloudboxScreenUrl, getCloudboxState, sendCloudboxInput } from '../api/cloudbox'
import { useCloudboxActivity } from '../composables/useCloudboxActivity'

/**
 * 右侧栏「云电脑」面板:看云端那台机器在干什么,并且能直接上手操作。
 *
 * 与「应用预览」「工作区」互斥共用同一条侧栏(见 ChatView 的 rightDock)。
 *
 * 三个刷新节奏分开:
 *   - 画面:平时 2 秒一张;有人操作或 agent 有动作后的几秒内加快到「上一张回来就取下一张」。
 *     这是"正在发生什么",操作完干等 2 秒才看到结果,体验就是"卡";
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
 * agent 光标滑过去最多 720ms:落下之前先别换新帧 —— 新帧里已经是点完的结果,
 * 提前换上就成了「页面先变、光标后到」,因果是反的。到点没落下(被打断)也自动放行。
 */
const FRAME_HOLD_MAX_MS = 1000

const source = ref('browser')      // browser | desktop
const paused = ref(false)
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
const stageRef = ref(null)
const screenRef = ref(null)

let frameTimer = null
let stateTimer = null
let inputErrorTimer = null
let frameLoading = false
let frameQueued = false
let lastActivityAt = 0
let holdFramesUntil = 0

const online = computed(() => {
  if (source.value === 'desktop') return !!state.value?.desktop?.enabled
  return !!state.value?.browser?.online
})

const statusText = computed(() => {
  if (stateError.value) return stateError.value
  if (inputError.value) return inputError.value
  if (!state.value) return '连接中…'
  if (source.value === 'desktop') {
    return state.value.desktop?.enabled
      ? `桌面 ${state.value.desktop.display}`
      : '该节点未启用桌面'
  }
  const b = state.value.browser || {}
  if (!b.online) return b.error || '云电脑离线'
  return b.title || b.url || '已连接'
})

const pageUrl = computed(() => state.value?.browser?.url || '')

/**
 * 坐标基准:浏览器档是视口(1280x800),桌面档是整块屏(752x529)。
 * 两者必须分开 —— 用浏览器视口去套桌面,点右下角会偏出一大截。
 * 状态还没回来时用画面本身的像素尺寸兜底(截图是 1:1 像素)。
 */
const viewport = computed(() => {
  const frame = frameSize.value
  if (source.value === 'desktop') {
    const d = state.value?.desktop || {}
    return { width: d.width || frame?.width || 1024, height: d.height || frame?.height || 768 }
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
    holdFramesUntil = Date.now() + FRAME_HOLD_MAX_MS
  },
  onLand: () => {
    holdFramesUntil = 0
    refreshSoon(150)
  }
})
const { cursor, effects, label: activityLabel } = activity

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
  return item.source === 'desktop' ? '桌面 · ' : '浏览器 · '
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
    frameUrl.value = url
    frameSize.value = { width: next.naturalWidth, height: next.naturalHeight }
    frameFailed.value = false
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
  // 加载途中切了来源:这张是另一路的画面,丢掉
  if (src === source.value) apply()
  if (frameQueued) {
    frameQueued = false
    scheduleFrame(0)
    return
  }
  if (props.visible && !paused.value) scheduleFrame()
}

/** 尽快取一帧(操作之后看结果);正在取就排在它后面 */
function refreshSoon(delay = 120) {
  if (frameLoading) {
    frameQueued = true
    return
  }
  scheduleFrame(delay)
}

/** 「立即刷新」按钮:绕过调度直接取,暂停时也能手动点一下看最新一帧 */
function refreshNow() {
  loadFrame()
  void refreshState()
}

function markActivity() {
  lastActivityAt = Date.now()
}

async function refreshState() {
  if (!props.visible) return
  try {
    state.value = await getCloudboxState()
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
  frameUrl.value = ''
  frameSize.value = null
  activity.reset()
  refreshSoon(0)
})

/** 从后台切回来:立刻补一帧,并把动作流拉起来(后台期间它们都停了) */
function onVisibilityChange() {
  if (document.hidden || !props.visible || paused.value) return
  refreshSoon(0)
  void refreshState()
  activity.start()
}

onMounted(() => document.addEventListener('visibilitychange', onVisibilityChange))

// ---------------------------------------------------------------- 输入转发

function flashError(message) {
  inputError.value = message
  if (inputErrorTimer) clearTimeout(inputErrorTimer)
  inputErrorTimer = setTimeout(() => { inputError.value = '' }, 4000)
}

async function send(payload) {
  if (!controlling.value || !online.value) return
  markActivity()
  try {
    // 带上 source:服务端据此决定走 CDP(浏览器)还是 xdotool(桌面)
    await sendCloudboxInput({ ...payload, source: source.value })
    refreshSoon()
  } catch (e) {
    flashError(e?.message || '操作未送达云电脑')
  }
}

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

/** 点击涟漪:把"这一次点击被算成了哪个位置"画出来,点偏了一眼就能看见 */
function showRipple(event) {
  const box = screenBox()
  if (!box) return
  activity.pulse(
    ((event.clientX - box.left) / box.width) * 100,
    ((event.clientY - box.top) / box.height) * 100
  )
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

  event.preventDefault()
  // preventScroll:聚焦不能顺手把侧栏滚一下,否则每次点击画面都会"跳"
  stageRef.value?.focus?.({ preventScroll: true })
  // 指针捕获:拖出画面边界时仍能收到 move/up,否则拖动会在边缘断掉
  stageRef.value?.setPointerCapture?.(event.pointerId)
  showRipple(event)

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
  if (!pointer || event.pointerId !== pointer.id) return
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
  // 右键已在 pointerdown 里转发,这里只挡掉浏览器自己的菜单
  event.preventDefault()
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
  document.removeEventListener('visibilitychange', onVisibilityChange)
  stopLoops()
  activity.dispose()
  if (inputErrorTimer) clearTimeout(inputErrorTimer)
})
</script>

<template>
  <aside class="cloudbox" aria-label="云电脑">
    <header class="cloudbox__header">
      <div class="cloudbox__title">
        <span class="cloudbox__dot" :class="{ 'is-on': online, 'is-busy': !state && !stateError }"></span>
        <strong>云电脑</strong>
        <span v-if="controlling && online" class="cloudbox__badge">控制中</span>
      </div>

      <div class="cloudbox__actions">
        <div class="cloudbox__seg" role="group" aria-label="画面来源">
          <button
            type="button"
            class="cloudbox__segbtn"
            :class="{ 'is-on': source === 'browser' }"
            @click="source = 'browser'"
          >浏览器</button>
          <button
            type="button"
            class="cloudbox__segbtn"
            :class="{ 'is-on': source === 'desktop' }"
            @click="source = 'desktop'"
          >桌面</button>
        </div>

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

        <button type="button" class="cloudbox__icon" title="收起" @click="emit('close')">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round">
            <path d="M6 6l12 12M18 6L6 18"/>
          </svg>
        </button>
      </div>
    </header>

    <div
      ref="stageRef"
      class="cloudbox__stage"
      :class="{ 'is-controlling': controlling && online }"
      tabindex="0"
      @pointerdown="onPointerDown"
      @pointermove="onPointerMove"
      @pointerup="onPointerUp"
      @pointercancel="onPointerUp"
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

  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 0;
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

/* "控制中"必须一眼可见:人以为在点自己屏幕、实际点的是云电脑,是很容易出事的状态 */
.cloudbox__badge {
  flex: 0 0 auto;
  padding: 1px 6px;
  border-radius: 999px;
  font-size: 11px;
  line-height: 16px;
  color: var(--warn-text, #b45309);
  background: var(--warn-weak, rgba(245, 158, 11, 0.1));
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
  padding: 12px;
  background: var(--bg-subtle, #f7faff);
  overflow: hidden;
  outline: none;
  position: relative;
  /* 画面盒子按「这块区域能给的宽和高」等比放到最大,见 .cloudbox__screen */
  container-type: size;
  /* 触摸/触控笔拖动时不要滚页面 —— 拖动是要发给云电脑的 */
  touch-action: none;

  /* 控制中给个十字光标:明确"点这里等于点云电脑" */
  &.is-controlling { cursor: crosshair; }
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
}
</style>
