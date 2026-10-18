import { nextTick, onBeforeUnmount, onMounted, ref } from 'vue'

/** 侧栏默认宽度 / 上下限,以及聊天区必须保留的最小宽度(参考 baize 的 useLeftEdgeResize)。 */
const DEFAULT_WIDTH = 480
const MIN_WIDTH = 320
const MAX_WIDTH = 1600
/**
 * 聊天区最少留多宽。
 *
 * <p>原来是 560:在 1440 的屏上侧栏占 260,预览最多只能拉到 ~620 —— 应用到「看页面」
 * 的宽度不够,和 Lovable 那种「预览可以吃掉大半个窗口」差得远。降到 360 后预览能到
 * ~840,再把上限比例抬到 0.9(原 0.75),几乎占满也不会把聊天区挤没。
 */
const MIN_CHAT_WIDTH = 360
const STORAGE_KEY = 'desktop.rightDock.width'

/**
 * 右侧栏拖拽调宽。
 *
 * <p>把手是侧栏左边缘的一条 10px 竖条:向左拖 = 变宽。宽度写进 localStorage,刷新后恢复,
 * 并在窗口变化时重新夹取 —— 上限要给聊天区留出空间(左侧会话列表宽度也算进去)。
 *
 * @param chatMainRef 聊天区根元素 ref(用它的 left 偏移算出左侧会话列表占宽)
 */
export function useDockResize(chatMainRef) {
  const width = ref(null)
  const resizing = ref(false)

  function maxAllowed() {
    const viewportWidth = window.innerWidth
    let reserve = MIN_CHAT_WIDTH
    const el = chatMainRef?.value
    if (el) {
      // left = 左侧会话列表占宽;侧栏再宽也不能把聊天区压到 MIN_CHAT_WIDTH 以下
      reserve += Math.max(0, el.getBoundingClientRect().left)
    }
    const cap = Math.min(MAX_WIDTH, viewportWidth - reserve, viewportWidth * 0.9)
    return Math.max(MIN_WIDTH, Math.round(cap))
  }

  function clamp(value) {
    return Math.round(Math.min(maxAllowed(), Math.max(MIN_WIDTH, value)))
  }

  try {
    const saved = Number(localStorage.getItem(STORAGE_KEY))
    if (Number.isFinite(saved) && saved > 0) width.value = clamp(saved)
  } catch {
    // localStorage 不可用(隐私模式等):用默认宽度
  }

  function onResizeStart(event) {
    if (event.button !== 0) return
    event.preventDefault()
    const startX = event.clientX
    const panelEl = event.currentTarget?.parentElement
    const startWidth = panelEl ? panelEl.getBoundingClientRect().width : (width.value || DEFAULT_WIDTH)
    resizing.value = true
    const onMove = moveEvent => {
      width.value = clamp(startWidth + (startX - moveEvent.clientX))
    }
    const onUp = () => {
      resizing.value = false
      document.body.classList.remove('dock-resizing')
      window.removeEventListener('mousemove', onMove)
      window.removeEventListener('mouseup', onUp)
      if (width.value != null) {
        try {
          localStorage.setItem(STORAGE_KEY, String(width.value))
        } catch {
          // 存不下就算了,不影响本次会话
        }
      }
    }
    document.body.classList.add('dock-resizing')
    window.addEventListener('mousemove', onMove)
    window.addEventListener('mouseup', onUp)
  }

  const onWindowResize = () => {
    if (width.value != null) width.value = clamp(width.value)
  }

  onMounted(() => {
    window.addEventListener('resize', onWindowResize)
    // 首次渲染后再夹一次:此时能读到真实的会话列表宽度
    nextTick(onWindowResize)
  })
  onBeforeUnmount(() => window.removeEventListener('resize', onWindowResize))

  return { width, resizing, onResizeStart, defaultWidth: DEFAULT_WIDTH, minWidth: MIN_WIDTH }
}
