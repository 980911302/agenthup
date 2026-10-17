/**
 * 浮窗的拖拽 / 缩放 / 最大化。
 *
 * <p>只做几何与指针事件,不碰任何 DOM 结构 —— 组件把返回的 `style` 直接绑到自己的容器上。
 * 坐标一律相对**父容器**(应用预览区),这样浮窗永远关在应用里,不会飘到整个页面乱跑。
 *
 * <p>刻意不写 localStorage:位置/尺寸只在本次打开期间有效。放进存储会带来一个问题 ——
 * 侧栏宽度变了以后,上次存的像素坐标会把窗口顶到可视区外,用户又没地方复位。
 *
 * <h3>为什么拖动 / 缩放期间不走响应式</h3>
 * 最早的写法是每次 pointermove 都写 `width/height/position` 三个 ref。指针在触控板上是
 * ~120Hz,于是每帧都会:① 让持有这几个 ref 的组件重新渲染(整个模板 vnode 全量 diff,
 * 连 ChatBody 的 props 一起过一遍);② 把新的 width/height 写回 DOM,触发整棵子树重排。
 * 面板里挂着消息列表、Markdown、输入框,这个代价远超一帧预算,表现就是「拉大很卡」。
 *
 * <p>现在改成:期间只写 DOM style(在下一帧的 rAF 里合批,连续指针事件只算一次),
 * 指针抬起时才把最终几何提交回 ref —— 那是**一次**渲染,而不是每帧一次。
 * 组件侧配 `.is-resizing`(见 AppAssistantPanel)把过渡、大阴影一并摘掉,重排只剩几何。
 */
import { onBeforeUnmount, ref } from 'vue'

/** 低于这个尺寸就没法用了(消息输入框 + 两三条对话) */
const MIN_WIDTH = 300
const MIN_HEIGHT = 340

/** dir → cursor;缩放时铺到 <html> 上,指针甩出卡片也不会跳回箭头 */
const RESIZE_CURSOR = {
  n: 'ns-resize',
  s: 'ns-resize',
  e: 'ew-resize',
  w: 'ew-resize',
  ne: 'nesw-resize',
  sw: 'nesw-resize',
  nw: 'nwse-resize',
  se: 'nwse-resize'
}

export function useFloatingWindow(options = {}) {
  const minWidth = options.minWidth || MIN_WIDTH
  const minHeight = options.minHeight || MIN_HEIGHT

  const width = ref(options.initialWidth || 360)
  const height = ref(options.initialHeight || 540)
  /** null = 贴父容器右下角(默认);有值表示用户拖过,用显式 left/top */
  const position = ref(null)
  const maximized = ref(false)
  /** 是否正在拖动/缩放(给 cursor 与「拖动中」样式用) */
  const dragging = ref(false)
  /** 缩放中(比 dragging 更窄:只驱动 .is-resizing 的性能降级样式) */
  const resizing = ref(false)
  /** 最大化前的几何,用于还原 */
  let restore = null
  /** 进行中的交互 */
  let session = null

  /**
   * 把当前几何写到元素上 —— 几何的**唯一**出口。
   *
   * <p>刻意不用 `:style` 绑定:那样每次指针移动都要经过 vnode diff,而且指针交互期间
   * 只要有别的响应式更新(流式 token 就够)让模板重渲染,Vue 会拿**旧的**几何把
   * 刚拖到一半的位置覆盖回去(见 runtime-dom 的 patchStyle,它无条件重写每个 key)。
   * 由调用方 `watchEffect(() => win.applyTo(el.value))` 驱动,拖拽期间两边互不干扰。
   */
  function applyTo(el) {
    if (!el) return
    const css = el.style
    if (maximized.value) {
      css.left = '0px'
      css.top = '0px'
      css.right = 'auto'
      css.bottom = 'auto'
      css.width = '100%'
      css.height = '100%'
      return
    }
    if (position.value) {
      css.left = position.value.left + 'px'
      css.top = position.value.top + 'px'
      css.right = 'auto'
      css.bottom = 'auto'
    } else {
      // 贴父容器右下角:不写死坐标,窗口跟容器一起变
      css.left = 'auto'
      css.top = 'auto'
      css.right = '0px'
      css.bottom = '0px'
    }
    css.width = width.value + 'px'
    css.height = height.value + 'px'
  }

  function hostSize(el) {
    const host = el?.parentElement
    if (!host) return { w: globalThis.innerWidth, h: globalThis.innerHeight }
    const rect = host.getBoundingClientRect()
    return { w: rect.width, h: rect.height }
  }

  function clamp(value, lo, hi) {
    if (hi < lo) return lo
    return Math.min(Math.max(value, lo), hi)
  }

  /** 把当前几何固化成显式 left/top:第一次拖动前需要先知道自己在哪 */
  function freeze(el) {
    if (position.value) return position.value
    const host = hostSize(el)
    const left = Math.max(0, host.w - width.value)
    const top = Math.max(0, host.h - height.value)
    position.value = { left, top }
    return position.value
  }

  /** 几何直接写 DOM(不经过响应式,见文件头注释) */
  function paint(el, geo) {
    el.style.left = geo.left + 'px'
    el.style.top = geo.top + 'px'
    el.style.width = geo.w + 'px'
    el.style.height = geo.h + 'px'
  }

  /**
   * 指针跟随:rAF 合批 + 全局光标 + 交互结束清理。
   *
   * @param el     尺寸要写到哪个元素上
   * @param onMove 每帧一次(已合批),参数是最后一次 pointermove 事件
   * @param onEnd  松手时调用一次(把临时几何提交回 ref)
   * @param cursor 交互期间的光标
   */
  function track(el, { onMove, onEnd, cursor }) {
    dragging.value = true
    const root = globalThis.document?.documentElement
    let frame = 0
    let pending = null
    const flush = () => {
      frame = 0
      const fn = pending
      pending = null
      if (fn) fn()
    }
    const move = event => {
      // 事件对象不池化,但只在下一帧消费,所以保留引用即可
      pending = () => onMove(event)
      if (!frame) frame = globalThis.requestAnimationFrame(flush)
    }
    const finish = () => {
      // 松手那一帧还没跑的话先补上,保证提交的几何跟指针最后位置一致
      if (frame) {
        globalThis.cancelAnimationFrame(frame)
        flush()
      }
      globalThis.removeEventListener('pointermove', move)
      globalThis.removeEventListener('pointerup', finish)
      globalThis.removeEventListener('pointercancel', finish)
      globalThis.removeEventListener('blur', finish)
      if (root) {
        root.classList.remove('is-ia-dragging')
        root.style.removeProperty('--ia-drag-cursor')
      }
      dragging.value = false
      resizing.value = false
      session = null
      if (onEnd) onEnd()
    }
    if (root) {
      root.classList.add('is-ia-dragging')
      if (cursor) root.style.setProperty('--ia-drag-cursor', cursor)
    }
    globalThis.addEventListener('pointermove', move, { passive: true })
    globalThis.addEventListener('pointerup', finish)
    globalThis.addEventListener('pointercancel', finish)
    // 窗口失焦时不会再有 pointerup:兜底收尾,别把全局的「禁选中 + 手型光标」留在页面上
    globalThis.addEventListener('blur', finish)
    session = { up: finish }
  }

  /** 头部按下 → 拖动。按钮上按下的不拖(否则点历史/收起会顺手把窗口拖走)。 */
  function onHeaderPointerDown(event, el) {
    if (event.button !== 0) return
    if (event.target?.closest?.('button, a, input, textarea, select')) return
    const host = hostSize(el)
    const start = freeze(el)
    const originX = event.clientX
    const originY = event.clientY
    const geo = { left: start.left, top: start.top, w: width.value, h: height.value }
    event.preventDefault()
    track(el, {
      cursor: 'grabbing',
      onMove: move => {
        geo.left = clamp(start.left + (move.clientX - originX), 0, host.w - geo.w)
        geo.top = clamp(start.top + (move.clientY - originY), 0, host.h - geo.h)
        paint(el, geo)
      },
      onEnd: () => {
        position.value = { left: geo.left, top: geo.top }
      }
    })
  }

  /**
   * 缩放。dir 支持四边与四角:n / s / e / w / ne / nw / se / sw。
   *
   * <p>按西/北侧时要同时改左上角坐标(否则窗口会「边缩边跑」),
   * 并且以「对边固定」为约束算尺寸,避免拖过界后跳变。
   */
  function onResizePointerDown(event, el, dir) {
    if (event.button !== 0) return
    const host = hostSize(el)
    const start = freeze(el)
    const originX = event.clientX
    const originY = event.clientY
    const startW = width.value
    const startH = height.value
    const geo = { left: start.left, top: start.top, w: startW, h: startH }
    event.preventDefault()
    event.stopPropagation()
    resizing.value = true
    track(el, {
      cursor: RESIZE_CURSOR[dir] || 'nwse-resize',
      onMove: move => {
        const dx = move.clientX - originX
        const dy = move.clientY - originY
        geo.left = start.left
        geo.top = start.top
        geo.w = startW
        geo.h = startH

        if (dir.includes('e')) {
          geo.w = clamp(startW + dx, minWidth, host.w - start.left)
        }
        if (dir.includes('s')) {
          geo.h = clamp(startH + dy, minHeight, host.h - start.top)
        }
        if (dir.includes('w')) {
          // 左边往右拖 → 变窄,同时 left 右移;上限是不能超过原右边界
          geo.w = clamp(startW - dx, minWidth, start.left + startW)
          geo.left = start.left + (startW - geo.w)
        }
        if (dir.includes('n')) {
          geo.h = clamp(startH - dy, minHeight, start.top + startH)
          geo.top = start.top + (startH - geo.h)
        }
        paint(el, geo)
      },
      onEnd: () => {
        // 一次性提交:组件只重渲染一次,而不是每帧一次
        width.value = geo.w
        height.value = geo.h
        position.value = { left: geo.left, top: geo.top }
      }
    })
  }

  function toggleMaximize() {
    if (maximized.value) {
      maximized.value = false
      if (restore) {
        position.value = restore.position
        width.value = restore.width
        height.value = restore.height
      }
      return
    }
    restore = { position: position.value, width: width.value, height: height.value }
    maximized.value = true
  }

  function reset() {
    maximized.value = false
    position.value = null
    width.value = options.initialWidth || 360
    height.value = options.initialHeight || 540
    restore = null
  }

  onBeforeUnmount(() => {
    if (session) session.up()
  })

  return {
    width, height, position, maximized, dragging, resizing, applyTo,
    onHeaderPointerDown, onResizePointerDown, toggleMaximize, reset
  }
}
