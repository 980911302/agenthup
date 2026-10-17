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
 * <p>现在改成:期间只写 DOM style(同步跟着事件走,不套 rAF —— 见 track 的注释),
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

  /**
   * 把当前几何固化成显式 left/top:第一次拖动前需要先知道自己在哪。
   *
   * <p>用两者的**实际矩形**相减,而不是 `容器宽 - width`:后者在边框、滚动偏移、
   * 小数像素下会差一两像素,按下的瞬间窗口会跳一下(拖动一开始就不跟手了)。
   */
  function freeze(el) {
    if (position.value) return position.value
    const host = el?.parentElement
    if (!el || !host) {
      position.value = {
        left: Math.max(0, globalThis.innerWidth - width.value),
        top: Math.max(0, globalThis.innerHeight - height.value)
      }
      return position.value
    }
    const hostRect = host.getBoundingClientRect()
    const rect = el.getBoundingClientRect()
    position.value = {
      left: Math.max(0, rect.left - hostRect.left - host.clientLeft),
      top: Math.max(0, rect.top - hostRect.top - host.clientTop)
    }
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
   * 指针跟随:指针捕获 + 直写 DOM + 全局光标 + 交互结束清理。
   *
   * <p><b>指针捕获是这里的关键。</b>浮卡是应用预览 iframe 的兄弟节点,而 iframe 覆盖整个
   * 预览区 —— 往外拉窗口时指针一定会离开卡片、落到 iframe 上。iframe 是独立文档,会
   * 直接吞掉 pointermove / pointerup:父页面从此收不到任何事件,表现就是「跟两下就冻住,
   * 指针挪回来再猛然跳一下」,而且松手事件丢失后 is-ia-dragging 会一直留在 <html> 上
   * (整页不能选中、光标一直抓手)。实测 12 次指针移动只收到 1 次。
   * 在按下时对卡片本身 setPointerCapture,事件就会一直重定向到它,跨 iframe、跨窗口边界都不断。
   *
   * @param el        尺寸要写到哪个元素上(也是捕获指针的元素)
   * @param onMove    每个 pointermove 调用一次(直接写 style,不排队)
   * @param onEnd     松手时调用一次(把临时几何提交回 ref)
   * @param cursor    交互期间的光标
   * @param pointerId 按下时的 pointerId(捕获用)
   */
  function track(el, { onMove, onEnd, cursor, pointerId }) {
    dragging.value = true
    const root = globalThis.document?.documentElement
    /**
     * 直接跟着事件改 style —— 不套 rAF。
     *
     * <p>写 style 只是标记失效,**不会触发同步布局**(只有读几何才会),浏览器在帧边界
     * 统一布局一次,所以「一帧多事件」并不会多算几遍;而套一层 rAF 反而让窗口比指针
     * 晚一帧(120Hz 上 8ms),跟手度更差。
     */
    const move = event => onMove(event)
    let finished = false
    const finish = () => {
      // pointerup / lostpointercapture / blur 都可能先到,只收尾一次
      if (finished) return
      finished = true
      globalThis.removeEventListener('pointermove', move)
      globalThis.removeEventListener('pointerup', finish)
      globalThis.removeEventListener('pointercancel', finish)
      globalThis.removeEventListener('lostpointercapture', finish)
      globalThis.removeEventListener('blur', finish)
      if (pointerId != null) {
        try {
          if (el.hasPointerCapture?.(pointerId)) el.releasePointerCapture(pointerId)
        } catch (_) {
          // 捕获已随 pointerup 自动释放
        }
      }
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
    // 捕获:事件从此刻起只发给卡片,指针压到 iframe 上也不会被吞(见方法注释)
    if (pointerId != null) {
      try {
        el.setPointerCapture?.(pointerId)
      } catch (_) {
        // 指针已经抬起(极快的点击)/ 老浏览器:退回普通 window 监听
      }
    }
    globalThis.addEventListener('pointermove', move, { passive: true })
    globalThis.addEventListener('pointerup', finish)
    globalThis.addEventListener('pointercancel', finish)
    // 捕获被系统收走(指针抬到窗口外、设备断连)时同样要收尾
    globalThis.addEventListener('lostpointercapture', finish)
    // 窗口失焦时不会再有 pointerup:兜底收尾,别把全局的「禁选中 + 手型光标」留在页面上
    globalThis.addEventListener('blur', finish)
    session = { up: finish }
  }

  /** 头部按下 → 拖动。按钮上按下的不拖(否则点历史/收起会顺手把窗口拖走)。 */
  function onHeaderPointerDown(event, el) {
    if (event.button !== 0) return
    // 最大化是「铺满容器」而不是一组几何数字:这时拖动会把 360×540 写回去,
    // 而 .is-max 的 class 还留着(样式与几何打架),所以最大化时不响应拖动。
    if (maximized.value) return
    if (event.target?.closest?.('button, a, input, textarea, select')) return
    const host = hostSize(el)
    const start = freeze(el)
    const originX = event.clientX
    const originY = event.clientY
    const geo = { left: start.left, top: start.top, w: width.value, h: height.value }
    event.preventDefault()
    track(el, {
      cursor: 'grabbing',
      pointerId: event.pointerId,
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
      pointerId: event.pointerId,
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
