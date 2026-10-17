/**
 * 浮窗的拖拽 / 缩放 / 最大化。
 *
 * <p>只做几何与指针事件,不碰任何 DOM 结构 —— 组件把返回的 `style` 直接绑到自己的容器上。
 * 坐标一律相对**父容器**(应用预览区),这样浮窗永远关在应用里,不会飘到整个页面乱跑。
 *
 * <p>刻意不写 localStorage:位置/尺寸只在本次打开期间有效。放进存储会带来一个问题 ——
 * 侧栏宽度变了以后,上次存的像素坐标会把窗口顶到可视区外,用户又没地方复位。
 */
import { computed, onBeforeUnmount, ref } from 'vue'

/** 低于这个尺寸就没法用了(消息输入框 + 两三条对话) */
const MIN_WIDTH = 300
const MIN_HEIGHT = 340

export function useFloatingWindow(options = {}) {
  const minWidth = options.minWidth || MIN_WIDTH
  const minHeight = options.minHeight || MIN_HEIGHT

  const width = ref(options.initialWidth || 360)
  const height = ref(options.initialHeight || 540)
  /** null = 贴父容器右下角(默认);有值表示用户拖过,用显式 left/top */
  const position = ref(null)
  const maximized = ref(false)
  /** 是否正在拖动/缩放(给 cursor 用,让「能拖」这件事有反馈) */
  const dragging = ref(false)
  /** 最大化前的几何,用于还原 */
  let restore = null
  /** 进行中的交互 */
  let session = null

  const style = computed(() => {
    if (maximized.value) {
      return { left: '0px', top: '0px', right: 'auto', bottom: 'auto', width: '100%', height: '100%' }
    }
    const base = { width: width.value + 'px', height: height.value + 'px' }
    if (!position.value) {
      return { ...base, left: 'auto', top: 'auto', right: '0px', bottom: '0px' }
    }
    return { ...base, left: position.value.left + 'px', top: position.value.top + 'px', right: 'auto', bottom: 'auto' }
  })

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

  function track(target, onMove, onEnd) {
    dragging.value = true
    const move = event => onMove(event)
    const up = () => {
      dragging.value = false
      globalThis.removeEventListener('pointermove', move)
      globalThis.removeEventListener('pointerup', up)
      globalThis.removeEventListener('pointercancel', up)
      if (onEnd) onEnd()
      session = null
    }
    globalThis.addEventListener('pointermove', move)
    globalThis.addEventListener('pointerup', up)
    globalThis.addEventListener('pointercancel', up)
    session = { target, up }
  }

  /** 头部按下 → 拖动。按钮上按下的不拖(否则点历史/收起会顺手把窗口拖走)。 */
  function onHeaderPointerDown(event, el) {
    if (event.button !== 0) return
    if (event.target?.closest?.('button, a, input, textarea, select')) return
    const host = hostSize(el)
    const start = freeze(el)
    const originX = event.clientX
    const originY = event.clientY
    event.preventDefault()
    track(el, move => {
      const left = clamp(start.left + (move.clientX - originX), 0, host.w - width.value)
      const top = clamp(start.top + (move.clientY - originY), 0, host.h - height.value)
      position.value = { left, top }
    })
  }

  /** 右下角按下 → 缩放。只改尺寸,不动左上角。 */
  function onResizePointerDown(event, el) {
    if (event.button !== 0) return
    const host = hostSize(el)
    const start = freeze(el)
    const originX = event.clientX
    const originY = event.clientY
    const startW = width.value
    const startH = height.value
    event.preventDefault()
    event.stopPropagation()
    track(el, move => {
      const maxW = Math.max(minWidth, host.w - start.left)
      const maxH = Math.max(minHeight, host.h - start.top)
      width.value = clamp(startW + (move.clientX - originX), minWidth, maxW)
      height.value = clamp(startH + (move.clientY - originY), minHeight, maxH)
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

  return { width, height, position, maximized, dragging, style, onHeaderPointerDown, onResizePointerDown, toggleMaximize, reset }
}
