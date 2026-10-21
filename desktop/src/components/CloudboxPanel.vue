<script setup>
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { cloudboxScreenUrl, getCloudboxState, sendCloudboxInput } from '../api/cloudbox'

/**
 * 右侧栏「云电脑」面板:看云端那台机器在干什么,并且能直接上手操作。
 *
 * 与「应用预览」「工作区」互斥共用同一条侧栏(见 ChatView 的 rightDock)。
 *
 * 两个刷新节奏分开:
 *   - 画面 2 秒一张(换 <img> 的 src),这是"正在发生什么";
 *   - 状态 5 秒一次(在线/URL/标题),变化没那么快,没必要每帧都打。
 * 面板不可见或页面在后台时全部暂停 —— 没人看还每 2 秒截一张,云节点 CPU 白烧。
 *
 * 交互的坐标换算在前端做:云节点只知道视口是 1280x800,不知道面板把画面缩成了多大。
 * 所以每次点击都要按 <img> 的实际显示尺寸折算,否则窄侧栏里点哪儿都偏。
 */
const props = defineProps({
  visible: { type: Boolean, default: false }
})
const emit = defineEmits(['close'])

const FRAME_MS = 2000
const STATE_MS = 5000

const source = ref('browser')      // browser | desktop
const paused = ref(false)
/**
 * 控制开关。默认开:用户点开这个面板多半就是想自己操作。
 * 关掉后画面照常刷新、但鼠标键盘不再转发 —— 避免「只想看看」时误点,
 * 把 agent 正在跑的流程点乱。
 */
const controlling = ref(true)
const frameUrl = ref('')
const state = ref(null)
const stateError = ref('')
const frameFailed = ref(false)
const inputError = ref('')
const stageRef = ref(null)
const imgRef = ref(null)
/** 点击涟漪:把"这一次点击被算成了哪个位置"画出来,点偏了一眼就能看见 */
const ripple = ref(null)

let frameTimer = null
let stateTimer = null
let inputErrorTimer = null
let refreshSoonTimer = null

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
 */
const viewport = computed(() => {
  if (source.value === 'desktop') {
    const d = state.value?.desktop || {}
    return { width: d.width || 1024, height: d.height || 768 }
  }
  const b = state.value?.browser || {}
  return { width: b.width || 1280, height: b.height || 800 }
})

/** 主动刷一帧(暂停时也能手动点一下) */
function refreshFrame() {
  if (!props.visible) return
  const url = cloudboxScreenUrl(source.value)
  // 预加载后再替换:直接换 <img> 的 src 会先清空再绘制,每 2 秒白一下,
  // 看起来像"页面在刷新"。预加载让旧帧一直显示到新帧解码完成。
  const next = new Image()
  next.onload = () => {
    frameFailed.value = false
    frameUrl.value = url
  }
  next.onerror = () => {
    frameFailed.value = true
    void refreshState()
  }
  next.src = url
}

/** 操作后尽快回一帧,让人马上看到结果(不打断 2 秒的常规节奏) */
function refreshSoon() {
  if (refreshSoonTimer) clearTimeout(refreshSoonTimer)
  refreshSoonTimer = setTimeout(refreshFrame, 120)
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

function tickFrame() {
  if (!props.visible || paused.value || document.hidden) return
  refreshFrame()
}

function startTimers() {
  stopTimers()
  refreshFrame()
  void refreshState()
  frameTimer = setInterval(tickFrame, FRAME_MS)
  stateTimer = setInterval(() => {
    if (!paused.value && !document.hidden) void refreshState()
  }, STATE_MS)
}

function stopTimers() {
  if (frameTimer) clearInterval(frameTimer)
  if (stateTimer) clearInterval(stateTimer)
  frameTimer = null
  stateTimer = null
}

watch(() => props.visible, visible => {
  if (visible) startTimers()
  else stopTimers()
}, { immediate: true })

watch(source, () => {
  frameFailed.value = false
  refreshFrame()
})

function onFrameError() {
  frameFailed.value = true
  // 图挂了通常意味着 Chromium 掉了:顺手刷新状态,把原因拿到面板上
  void refreshState()
}

// ---------------------------------------------------------------- 输入转发

function flashError(message) {
  inputError.value = message
  if (inputErrorTimer) clearTimeout(inputErrorTimer)
  inputErrorTimer = setTimeout(() => { inputError.value = '' }, 4000)
}

async function send(payload) {
  if (!controlling.value || !online.value) return
  try {
    // 带上 source:服务端据此决定走 CDP(浏览器)还是 xdotool(桌面)
    await sendCloudboxInput({ ...payload, source: source.value })
    refreshSoon()
  } catch (e) {
    flashError(e?.message || '操作未送达云电脑')
  }
}

/**
 * 屏幕坐标 → 云节点视口坐标。
 *
 * <p><b>必须用 <img> 的盒子,不是外层 stage 的盒子</b>:stage 有 12px 内边距,
 * 画面在里面还按等比缩放居中。拿 stage 的 rect 去折算,等于把"容器的左上角"
 * 当成"图像的左上角",点哪儿都偏(而且窗口越窄偏得越多)—— 这是"鼠标完全
 * 点不中、但键盘还能用"的根因:键盘不依赖坐标。
 *
 * <p>图片用 max-width/max-height 等比缩放时,元素盒子就是可见图像区域,
 * 所以按 img 的 rect 做线性折算即可;再夹到视口范围内,避免边缘越界。
 */
function toViewport(event) {
  const box = imgRef.value?.getBoundingClientRect() || event.currentTarget.getBoundingClientRect()
  if (!box.width || !box.height) return null
  const x = ((event.clientX - box.left) / box.width) * viewport.value.width
  const y = ((event.clientY - box.top) / box.height) * viewport.value.height
  return {
    x: Math.max(0, Math.min(viewport.value.width - 1, Math.round(x))),
    y: Math.max(0, Math.min(viewport.value.height - 1, Math.round(y)))
  }
}

/** 点内边距/黑边时不算点中了画面,直接忽略,免得把点击打到画面边角上 */
function insideImage(event) {
  const box = imgRef.value?.getBoundingClientRect()
  if (!box) return true
  return event.clientX >= box.left && event.clientX <= box.right
    && event.clientY >= box.top && event.clientY <= box.bottom
}

let rippleTimer = null
function showRipple(event) {
  const stage = stageRef.value?.getBoundingClientRect()
  if (!stage) return
  ripple.value = { x: event.clientX - stage.left, y: event.clientY - stage.top }
  if (rippleTimer) clearTimeout(rippleTimer)
  rippleTimer = setTimeout(() => { ripple.value = null }, 360)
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
  // 点在画面外的留白/黑边上不算点击,否则会把点击打到画面边角
  if (!insideImage(event)) return
  const point = toViewport(event)
  if (!point) return

  event.preventDefault()
  stageRef.value?.focus?.()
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
  stopTimers()
  if (inputErrorTimer) clearTimeout(inputErrorTimer)
  if (refreshSoonTimer) clearTimeout(refreshSoonTimer)
  if (rippleTimer) clearTimeout(rippleTimer)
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
          @click="paused = !paused; paused || refreshFrame()"
        >
          <svg v-if="!paused" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round">
            <path d="M9 5v14M15 5v14"/>
          </svg>
          <svg v-else viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linejoin="round">
            <path d="M7 4.5v15l12-7.5z"/>
          </svg>
        </button>

        <button type="button" class="cloudbox__icon" title="立即刷新" @click="refreshFrame(); void refreshState()">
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
      <img
        v-if="frameUrl && !frameFailed"
        ref="imgRef"
        class="cloudbox__frame"
        :src="frameUrl"
        alt="云电脑实时画面"
        draggable="false"
        @error="onFrameError"
      >
      <span
        v-if="ripple"
        class="cloudbox__ripple"
        :style="{ left: ripple.x + 'px', top: ripple.y + 'px' }"
        aria-hidden="true"
      ></span>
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
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 0;
  background: var(--bg-panel, #ffffff);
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
  color: var(--text-primary, #0f172a);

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
  background: #cbd5e1;
  flex: 0 0 8px;

  &.is-on { background: #22c55e; }
  &.is-busy { animation: cloudbox-pulse 1.2s ease-in-out infinite; }
}

/* "控制中"必须一眼可见:人以为在点自己屏幕、实际点的是云电脑,是很容易出事的状态 */
.cloudbox__badge {
  flex: 0 0 auto;
  padding: 1px 6px;
  border-radius: 999px;
  font-size: 11px;
  line-height: 16px;
  color: #b45309;
  background: #fef3c7;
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
  background: var(--bg-subtle, #f1f5f9);
}

.cloudbox__segbtn {
  border: 0;
  background: transparent;
  padding: 3px 10px;
  border-radius: 999px;
  font-size: 12px;
  color: var(--text-secondary, #64748b);
  cursor: pointer;
  transition: background .15s, color .15s;

  &.is-on {
    background: #ffffff;
    color: var(--text-primary, #0f172a);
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
  color: var(--text-secondary, #64748b);
  cursor: pointer;

  svg { width: 16px; height: 16px; }
  &:hover { background: var(--bg-subtle, #f1f5f9); color: var(--text-primary, #0f172a); }
  &.is-on { background: var(--accent-weak, #e0f2fe); color: var(--accent, #0284c7); }
}

.cloudbox__stage {
  flex: 1;
  min-height: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 12px;
  background: var(--bg-subtle, #f8fafc);
  overflow: hidden;
  outline: none;
  /* 涟漪是相对这块定位的 */
  position: relative;
  /* 触摸/触控笔拖动时不要滚页面 —— 拖动是要发给云电脑的 */
  touch-action: none;

  /* 控制中给个十字光标:明确"点这里等于点云电脑" */
  &.is-controlling { cursor: crosshair; }
  &.is-controlling:focus-visible { box-shadow: inset 0 0 0 2px var(--accent, #0284c7); }
}

.cloudbox__frame {
  max-width: 100%;
  max-height: 100%;
  object-fit: contain;
  border-radius: 8px;
  border: 1px solid var(--accent-border, #e5eaf3);
  background: #ffffff;
  /* 画面里的文字是像素,别让浏览器再平滑一次 */
  image-rendering: -webkit-optimize-contrast;
  /* 拖拽选取会拦截 mousedown,拖不到云电脑里去 */
  user-select: none;
}

.cloudbox__placeholder {
  flex-direction: column;
  align-items: center;
  gap: 10px;
  color: var(--text-tertiary, #94a3b8);
  font-size: 13px;
  text-align: center;
  padding: 24px;

  svg { width: 34px; height: 34px; opacity: .6; }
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
  color: var(--text-secondary, #64748b);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.cloudbox__url {
  color: var(--text-tertiary, #94a3b8);
  text-decoration: none;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;

  &:hover { text-decoration: underline; }
}
</style>
