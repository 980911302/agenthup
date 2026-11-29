<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, provide, ref, watch, watchEffect } from 'vue'
import { ChatBody, MessageInput, WorkspaceDrawer, toast } from '@agenthub-cloud/ui'
import { buildTurns } from '@agenthub-cloud/chat'
import { useChatRun } from '../composables/useChatRun'
import { useFloatingWindow } from '../composables/useFloatingWindow'
import AppAssistantHistory from './AppAssistantHistory.vue'
import { assistantClientTools, client } from '../lib/chatClient'
import { getSessionTimeline, listSession } from '../api/session'
import { uploadWorkspaceFile } from '../api/workspace'
import { genId } from '../utils/id'

/**
 * 应用内助手 —— **浮在应用页面上**,不是侧栏里的一块。
 *
 * <p>形态对齐 baize 的 `AppAssistant`:它是 iframe 的兄弟节点,只要应用配了助手就常驻,
 * 不需要在顶栏放一个开关。折叠时是一个圆形气泡,展开是压在应用右下角的**浮窗**。
 *
 * <p>浮窗可**拖动 / 缩放 / 双击头部最大化**(见 useFloatingWindow)。空间面板不再以
 * 全屏浮层打开 —— 那种形态会盖住应用且无法拖动;现在它是卡片内的一块,复用了 ChatView
 * 已有的 `:deep(.ws-drawer)` 停靠写法。
 *
 * <p>协议与聊天 UI 都来自私有包,这里只做端内组装 —— 与 CLAUDE.md 的
 * 「协议/UI 变更改包发版,不要在端内重写」一致。
 */
const props = defineProps({
  /** openApp 下发的助手上文;null 表示该应用没有助手,组件不渲染 */
  assistant: { type: Object, default: null },
  /** 应用名:标题显示「<应用名> 助手」,比读智能体名(可能是会话标题)好看且稳定 */
  appName: { type: String, default: '' }
})

const run = useChatRun({ clientTools: assistantClientTools })
const cardRef = ref(null)
const sessionId = ref('')
const bodyRef = ref(null)
const ready = ref(false)

/** 展开/折叠(组件自己管,父级不需要开关) */
const open = ref(false)
/**
 * 是否已经打开过一次。
 * 首次打开后卡片保持挂载(用 v-show 收起),之后的开关就不再重新挂
 * ChatBody / MessageInput —— 这两个是重组件,每次 v-if 重建会有明显卡顿。
 */
const everOpened = ref(false)
/** 历史对话:整张卡片让给独立页面(见 AppAssistantHistory),不再是标题下的内嵌下拉 */
const historyOpen = ref(false)
/** 空间面板:助手自己的运行工作区,在卡片内展开 */
const spaceOpen = ref(false)
const workspaceDrawerRef = ref(null)
const targetWorkspacePath = ref('')

function openWorkspaceFile(filePath) {
  if (!filePath) return
  historyOpen.value = false
  targetWorkspacePath.value = filePath
  spaceOpen.value = true
  nextTick(() => {
    workspaceDrawerRef.value?.locateAndHighlight?.(filePath)
  })
}

provide('openWorkspaceFile', openWorkspaceFile)

/**
 * 输入框的「本轮」资源。
 *
 * <p>应用助手的智能体是固定的,但**技能/知识库是按本轮选的**(技能不落库、
 * 知识库存 `ai_chat_session_kb`),所以这两个选择器对它有意义,不该跟着 compact 一起藏掉。
 * 附件同理 —— 那个 `+` 一直是渲染着的,只是之前没人接 `upload` 事件,点了没反应。
 */
const inputRef = ref(null)
const skills = ref([])
const skillIds = ref([])
const kbs = ref([])
const kbIds = ref([])
const kbLoading = ref(false)
/** 时间线:首屏 loading、更早一页 loading、是否还有更早 */
const timelineLoading = ref(false)
const timelineLoadingMore = ref(false)
const timelineHasMore = ref(false)
/**
 * 包内「待发送附件」。附件落在**会话工作区**的 uploads/ 下,换会话/新对话时如果不清掉,
 * 它们会带着上一段会话的路径发出去 —— 新会话的模型读不到那个文件,静默变成死链。
 * 包内没有「清空全部」的 API,只能自己记着,逐条 dropPending。
 */
const pendingAttachments = new Set()

const win = useFloatingWindow({ initialWidth: 360, initialHeight: 540 })

// 几何由 useFloatingWindow 直接写 DOM(不走 :style),拖动/缩放期间不触发任何渲染
watchEffect(() => win.applyTo(cardRef.value))

/** 气泡位置(相对应用区);null = 默认贴右下角 */
const fabRef = ref(null)
const fabPos = ref(null)
const fabStyle = computed(() => (fabPos.value
  ? { left: fabPos.value.left + 'px', top: fabPos.value.top + 'px', right: 'auto', bottom: 'auto' }
  : {}))
/** 拖动中发现位移才开始移动,否则算点击 */
const FAB_DRAG_THRESHOLD = 4

function clampTo(value, lo, hi) {
  if (hi < lo) return lo
  return Math.min(Math.max(value, lo), hi)
}

/** 气泡所在容器(应用预览区)的尺寸 */
function containerBox() {
  const host = fabRef.value?.parentElement
  if (!host) return { w: globalThis.innerWidth, h: globalThis.innerHeight, left: 0, top: 0 }
  const rect = host.getBoundingClientRect()
  return { w: rect.width, h: rect.height, left: rect.left, top: rect.top }
}

/**
 * 气泡拖动。
 *
 * <p>和普通浮窗不同:气泡本身也是「点击打开」的按钮,所以必须区分「拖」和「点」——
 * 位移超过阈值才算拖,否则松手就打开卡片。否则一拖就顺手弹出窗口。
 */
function onFabPointerDown(event) {
  if (event.button !== 0) return
  const el = fabRef.value
  if (!el) return
  const host = containerBox()
  const rect = el.getBoundingClientRect()
  const startLeft = rect.left - host.left
  const startTop = rect.top - host.top
  const originX = event.clientX
  const originY = event.clientY
  let moved = false
  event.preventDefault()

  // 拖动期间直接写 style,松手才提交回 fabPos —— 每帧改 ref 会让整个面板跟着重渲染
  let next = { left: startLeft, top: startTop }
  const onMove = move => {
    const dx = move.clientX - originX
    const dy = move.clientY - originY
    if (!moved && Math.abs(dx) + Math.abs(dy) < FAB_DRAG_THRESHOLD) return
    moved = true
    next = {
      left: clampTo(startLeft + dx, 0, host.w - rect.width),
      top: clampTo(startTop + dy, 0, host.h - rect.height)
    }
    el.style.left = next.left + 'px'
    el.style.top = next.top + 'px'
    el.style.right = 'auto'
    el.style.bottom = 'auto'
  }
  const onUp = upEvent => {
    globalThis.removeEventListener('pointermove', onMove)
    globalThis.removeEventListener('pointerup', onUp)
    globalThis.removeEventListener('pointercancel', onUp)
    globalThis.removeEventListener('lostpointercapture', onUp)
    globalThis.document?.documentElement.classList.remove('is-ia-dragging')
    try {
      if (el.hasPointerCapture?.(event.pointerId)) el.releasePointerCapture(event.pointerId)
    } catch (error) {
      // 捕获已随 pointerup 自动释放
    }
    // 只有真正的 pointerup 才算「点了一下」:pointercancel / 捕获被系统收走时
    // 用户按着的是一段被打断的拖动,这时弹出卡片是误触。
    const aborted = upEvent?.type === 'pointercancel' || upEvent?.type === 'lostpointercapture'
    if (moved) fabPos.value = next
    else if (!aborted) openCard()
  }
  globalThis.document?.documentElement.classList.add('is-ia-dragging')
  // 同浮窗缩放:气泡也压在预览 iframe 上,拖出去以后 iframe 会吞掉 pointermove/pointerup。
  // 不捕获的话不光拖不动,连「松手」都收不到 —— 气泡会跟着指针乱跑(幽灵拖动)。
  try {
    el.setPointerCapture?.(event.pointerId)
  } catch (error) {
    // 指针已经抬起(极快的点击):退回普通 window 监听
  }
  globalThis.addEventListener('pointermove', onMove)
  globalThis.addEventListener('pointerup', onUp)
  globalThis.addEventListener('pointercancel', onUp)
  globalThis.addEventListener('lostpointercapture', onUp)
}

/** 打开卡片:让卡片右下角贴着气泡,视觉上像是从气泡长出来 */
function openCard() {
  if (fabPos.value) {
    const host = containerBox()
    const fabWidth = fabRef.value?.offsetWidth || 96
    const fabHeight = fabRef.value?.offsetHeight || 42
    const left = clampTo(fabPos.value.left - (win.width.value - fabWidth), 0, host.w - win.width.value)
    const top = clampTo(fabPos.value.top - (win.height.value - fabHeight), 0, host.h - win.height.value)
    win.position.value = { left, top }
  }
  everOpened.value = true
  open.value = true
}

const turns = run.turns
const streaming = computed(() => run.status.value === 'streaming')
const canSend = computed(() => ready.value && !streaming.value)
/** 标题优先「应用名 助手」;智能体名可能是「会话标题 + 后缀」,又长又生硬,只放 tooltip */
const title = computed(() => {
  const name = props.appName.trim()
  return name ? name + ' 助手' : '应用助手'
})
const titleHint = computed(() => props.assistant?.agentName || title.value)

/**
 * 头像:用 Lucide 的 `bot` 图标(ISC License,https://lucide.dev/icons/bot),
 * 内联而非引依赖 —— 24×24 线性、stroke 2,与项目其余图标同一规格。不用 emoji:
 * emoji 在各平台字形不一致,放在功能入口上既不稳定也不够设计感;
 * 只有应用显式配了图片地址(icon 是 URL/data URI)时才改成图片。
 */
const avatarImage = computed(() => {
  const icon = (props.assistant?.icon || '').trim()
  if (!icon) return ''
  return /^(https?:)?\/\//.test(icon) || icon.startsWith('data:image') ? icon : ''
})
const spaceProjectId = computed(() => props.assistant?.projectId ?? null)

/** 空态建议:点一下直接发出去,省得使用者不知道能问什么 */
const emptyPrompts = [
  '当前页面上有什么?',
  '这个应用能做什么?',
  '帮我整理一份使用说明'
]

/** 展开历史页(它自己拉数据;打开即重拉,免得列表过期) */
function toggleHistory() {
  historyOpen.value = !historyOpen.value
  if (historyOpen.value) spaceOpen.value = false
}

/**
 * 输入框资源:技能(当前用户私有的)与知识库。
 *
 * <p>和对话页走同一份来源(`client.resources.options` / `client.knowledgeBases.desktop`),
 * 差别只是失败时静默降级成空列表 —— 助手不能因为资源列表拉不到就整个不能用。
 */
async function loadComposerOptions() {
  kbLoading.value = true
  const [skillRes, kbRes] = await Promise.allSettled([
    client.resources.options(),
    client.knowledgeBases.desktop({ status: '0' })
  ])
  skills.value = skillRes.status === 'fulfilled'
    ? (skillRes.value?.data || []).filter(skill => String(skill?.visibility || '').toUpperCase() === 'PRIVATE')
    : []
  kbs.value = kbRes.status === 'fulfilled' ? (kbRes.value?.data || []) : []
  kbLoading.value = false
}

/**
 * 附件上传:包内的 `upload` 事件(点 `+`、拖文件、粘贴图片都会触发)。
 * item 是包内维护的那一条 pending 记录,成功后把 path/名称/大小回填给它,
 * 失败要 dropPending,否则那条「上传中」会永久卡在输入框里。
 */
function uploadAttachment(file, item) {
  const ctx = props.assistant
  if (!ctx?.agentId) return
  pendingAttachments.add(item)
  // 上传落的是**会话工作区**(uploads/ 在 sessionId 目录下)。上传期间用户点了新对话
  // 或切了会话,这条附件就会指向上一段会话的目录 —— 新会话的模型读不到,静默变成死链。
  const targetSessionId = sessionId.value
  uploadWorkspaceFile(targetSessionId, file, null, ctx?.projectId ?? null)
    .then(res => {
      if (sessionId.value !== targetSessionId) {
        inputRef.value?.dropPending(item)
        toast('会话已切换,「' + item.name + '」已从待发送里移除,请在新会话里重新选择')
        return
      }
      const data = res?.data || {}
      item.path = data.path
      item.name = data.name || item.name
      item.mime = data.mime || item.mime
      item.size = data.size != null ? data.size : item.size
      item.uploading = false
    })
    .catch(error => {
      item.uploading = false
      toast('「' + item.name + '」上传失败:' + (error?.msg || error?.message || '请重试'))
      inputRef.value?.dropPending(item)
    })
}

/** 空间面板与历史页互斥:两者都盖住卡片内容,同时开只会互相遮挡 */
function toggleSpace() {
  spaceOpen.value = !spaceOpen.value
  if (spaceOpen.value) historyOpen.value = false
}

/** 输入框改了本轮技能/知识库 */
function onSkillsChange(ids) {
  skillIds.value = Array.isArray(ids) ? ids : []
}

function onKbsChange(ids) {
  kbIds.value = Array.isArray(ids) ? ids : []
}

/** 包内「管理知识库」:浮窗里没有知识库管理页,指回桌面主界面的入口,别让它点了没反应 */
function onManageKb() {
  toast('知识库的增删改在左侧「知识库」里,这里只选本轮要检索的')
}

/** 历史页删掉一条:删的正是当前这条,就换一段新对话,别让面板空对着一个不存在的会话 */
function onHistoryRemoved(id) {
  if (id && id === sessionId.value) void newSession()
}

/**
 * 会话:复用该运行项目下最近的会话;没有就开一个新的。
 *
 * <p>只按 projectId 过滤:后端 /ai/chat/run 目前没有接收 sessionType 的字段,
 * 按它过滤会永远查不到。运行项目是助手专用的,projectId 本身就是隔离边界。
 */
async function resolveSession() {
  const ctx = props.assistant
  if (!ctx?.agentId) return
  ready.value = false
  if (!ctx.projectId) {
    // 理论上后端一定会给运行项目;真缺了就退化成「本次打开内的一段新对话」,
    // 不能把 ready 永远停在 false(那样输入框是死的,用户只会觉得坏了)。
    run.setTurns([])
    sessionId.value = genId()
    ready.value = true
    return
  }
  let sid = ''
  try {
    const res = await listSession({ pageNum: 1, pageSize: 1, projectId: ctx.projectId })
    const rows = Array.isArray(res?.rows) ? res.rows : []
    sid = rows[0]?.sessionId || ''
  } catch (error) {
    sid = ''
  }
  sessionId.value = sid || genId()
  // 关键:会话是「第一次发送」时由后端创建的。没有历史会话时不能 recover/watch ——
  // 那会必然报「会话不存在或无权访问」,把 ready 卡死,输入框永久禁用(真实踩过)。
  // 已有历史会话才恢复:失败也只影响历史回放,不能挡住发送。
  if (sid) {
    await loadTimeline(sid)
    try {
      await run.watchSession(sid)
      await run.recoverSession(sid)
    } catch (error) {
      console.warn('[assistant] 恢复历史会话失败,仍可继续对话:', error?.msg || error)
    }
  } else {
    run.setTurns([])
    timelineHasMore.value = false
  }
  ready.value = true
}

/**
 * 拉一页历史消息塞进消息区。
 *
 * <p>**这是会话切换必须做的一步**:SDK 的 `recoverSession` 只负责「接管还在跑的 run」,
 * 它不读消息表 —— 只调它的话,切到另一段会话看到的仍是上一段对话的内容(会话 id 换了、
 * 画面没换),是比「新对话没反应」更隐蔽的错。消息只能走时间线接口 + `buildTurns`,
 * 与 ChatView 的 reloadTimeline 同一套。
 */
async function loadTimeline(id) {
  if (!id) return
  timelineLoading.value = true
  try {
    const res = await getSessionTimeline(id, { limit: 50 })
    // 竞态:快速连点两条会话时,先发的那条可能后回来 —— 只认「还是当前会话」的那次响应,
    // 否则画面会被上一段的旧数据盖掉(会话 id 与消息又对不上)。
    if (sessionId.value !== id) return
    const rows = Array.isArray(res?.data) ? res.data : (res?.data?.rows || res?.rows || [])
    run.setTurns(buildTurns(rows, res?.specialEvents, res?.runs || res?.data?.runs))
    timelineHasMore.value = !!res?.hasMore
  } catch (error) {
    if (sessionId.value !== id) return
    console.warn('[assistant] 加载会话消息失败:', error?.msg || error)
    run.setTurns([])
    timelineHasMore.value = false
  } finally {
    // 数据写入要防串台,但 loading 是 UI 标志:无条件复位,否则被竞态丢弃的那次
    // 会把它永远停在 true(消息区一直显示骨架屏 / 翻页转圈)。
    timelineLoading.value = false
  }
}

/** 往上翻:取更早一页,拼在当前消息前面 */
async function loadOlder() {
  if (timelineLoadingMore.value || streaming.value) return
  const turns = run.turns.value
  const beforeMessageId = turns[0]?.userMsg?.messageId
  if (!beforeMessageId) return
  const targetId = sessionId.value
  timelineLoadingMore.value = true
  try {
    const res = await getSessionTimeline(targetId, { limit: 50, beforeMessageId })
    // 翻页途中切了会话:这一页属于上一段对话,拼进来就串了
    if (sessionId.value !== targetId) return
    const rows = res?.data?.rows || res?.data || res?.rows || []
    const older = buildTurns(rows, res?.specialEvents, res?.runs || res?.data?.runs)
    if (older.length) run.turns.value = [...older, ...run.turns.value]
    timelineHasMore.value = !!res?.hasMore
  } catch (error) {
    console.warn('[assistant] 加载更早消息失败:', error?.msg || error)
  } finally {
    timelineLoadingMore.value = false
  }
}

function onLoadOlder() {
  bodyRef.value?.preparePrepend?.()
  void loadOlder().finally(() => bodyRef.value?.prependAdjustment?.())
}

/** 后端把会话的知识库存成逗号分隔串,这里统一成 number[](与 ChatView 一致) */
function parseKbIds(raw) {
  if (Array.isArray(raw)) return raw.map(Number).filter(Boolean)
  if (!raw) return []
  return String(raw).split(',').map(item => Number(item.trim())).filter(Boolean)
}

/**
 * 切到某条历史会话(历史页点一条)。
 *
 * <p>参数是历史页的整行(不是光一个 id):会话自己的知识库绑在 `ai_chat_session_kb` 上,
 * 切过去要按这行恢复勾选;否则面板还带着上一段会话的选择,下一条消息会把这条会话的
 * 知识库整组覆盖掉(ChatView 的 switchSession 也是这么做的)。
 */
async function switchSession(row) {
  const id = typeof row === 'string' ? row : row?.sessionId
  if (!id) return
  historyOpen.value = false
  if (id === sessionId.value) return
  ready.value = false
  sessionId.value = id
  if (typeof row !== 'string') kbIds.value = parseKbIds(row?.kbIds)
  resetComposerInput()
  await loadTimeline(id)
  try {
    await run.watchSession(id)
    await run.recoverSession(id)
  } catch (error) {
    console.warn('[assistant] 打开历史会话失败,仍可继续对话:', error?.msg || error)
  }
  ready.value = true
}

/**
 * 新开一段对话。
 *
 * <p><b>必须走 `run.setTurns([])`,不能只 `detach()`</b>:detach 只退订当前 run
 * (清 activeRunId、状态回 idle),消息列表 `state.turns` 原封不动 —— 点完「新对话」
 * 屏幕上还是上一段对话,看起来就是「点了没反应」(真实反馈)。
 * setTurns 内部正是 detach + 换数组 + 状态回 idle,是 SDK 给这件事准备的唯一入口。
 *
 * <p>会话行本身是「第一次发送」时由后端建的(`/ai/chat/session` 没有空的创建接口,
 * 上传接口用 requireOrCreateSession 顺带建),所以这里能做的只有:清消息、换 id。
 */
function newSession() {
  historyOpen.value = false
  spaceOpen.value = false
  run.setTurns([])
  timelineHasMore.value = false
  timelineLoadingMore.value = false
  sessionId.value = genId()
  // 本轮技能/知识库跟着复位:新会话不该继承上一段的选择
  skillIds.value = []
  kbIds.value = []
  resetComposerInput()
  // 新会话还不存在,不能 watch(否则报「会话不存在」并卡死输入框);
  // 发送时后端会建会话,SDK 自己会订阅。
  ready.value = true
  void focusInput()
  toast('已开始新对话,发出第一条消息后会进入历史')
}

/**
 * 清掉输入框里的草稿与待发送附件。
 *
 * <p>草稿留着会让人以为「新对话把原话接过去了」;附件更要紧 —— 它的路径属于上一段
 * 会话的工作区,发到新会话里模型读不到。切换会话同样要清。
 */
function resetComposerInput() {
  inputRef.value?.setText?.('')
  for (const item of pendingAttachments) inputRef.value?.dropPending?.(item)
  pendingAttachments.clear()
}

/** 把焦点放回输入框:新开对话以后光标就该在那儿 */
async function focusInput() {
  await nextTick()
  cardRef.value?.querySelector('.chat-input__textarea')?.focus()
}

async function send(data) {
  if (!canSend.value) return
  const text = typeof data === 'string' ? data : (data?.content || '')
  if (!text.trim()) return
  const attachments = Array.isArray(data?.attachments) ? data.attachments : []
  // 输入框把本轮勾选的知识库一起带上来;没带就用面板里保存的那份
  const pickedKbIds = Array.isArray(data?.kbIds) ? data.kbIds : kbIds.value
  const payload = {
    sessionId: sessionId.value,
    agentId: props.assistant.agentId,
    projectId: props.assistant.projectId,
    message: text,
    skillIds: skillIds.value,
    kbIds: pickedKbIds
  }
  if (attachments.length) payload.attachments = attachments
  const result = await run.send(text, payload)
  bodyRef.value?.scrollToBottom?.(true)
  if (!result) return
  // @ 技能是「本轮」语义:发出去就清空,否则后面每轮都重复注入一遍技能正文
  skillIds.value = []
  kbIds.value = pickedKbIds
  // 包内在发送成功时已经把待发送清空了,这边同步清掉引用
  pendingAttachments.clear()
}

/** 双击头部最大化 / 还原 */
function onHeaderDoubleClick() {
  win.toggleMaximize()
}

/**
 * 输入框的 placeholder 由包内按 compact 决定,非紧凑那句是给宽屏写的
 * (「随便问点什么——输入 @ 唤出技能,输入 / 使用快捷指令」),在 360px 的卡片里会折两行。
 * 只改这一个属性,包以后给 placeholder prop 时应换成 prop(类名/属性丢了最差退回长文案)。
 */
const SHORT_PLACEHOLDER = '问点什么…'

async function patchPlaceholder() {
  await nextTick()
  const textarea = cardRef.value?.querySelector('.chat-input__textarea')
  if (textarea && textarea.getAttribute('placeholder') !== SHORT_PLACEHOLDER) {
    textarea.setAttribute('placeholder', SHORT_PLACEHOLDER)
  }
}

watch(open, value => {
  if (!value) {
    // 收起卡片时把两个盖在内容上的面板收掉:重开应当回到对话,
    // 而不是「上次停在历史页」——那会让人以为点错了。
    historyOpen.value = false
    spaceOpen.value = false
    return
  }
  void patchPlaceholder()
})

/** Esc:先退出历史页,再退空间,最后收起浮窗 */
function onKeydown(event) {
  if (event.key !== 'Escape' || !open.value) return
  // 输入框里的 Esc 已经有人管:包内处理 @ 技能 / 快捷指令弹层时会 preventDefault。
  // 那种情况再收起整张卡片,就是「想关下拉却把面板关了」。
  if (event.defaultPrevented) return
  if (historyOpen.value) {
    historyOpen.value = false
    return
  }
  if (spaceOpen.value) {
    spaceOpen.value = false
    return
  }
  open.value = false
}

onMounted(() => {
  window.addEventListener('keydown', onKeydown)
  // 没有助手(存量应用)时组件整体不渲染,别为它白打两个资源接口
  if (props.assistant?.agentId) void loadComposerOptions()
})
onBeforeUnmount(() => window.removeEventListener('keydown', onKeydown))

// 换应用/换助手 → 收起、复位几何并重新解析(对齐 baize 的 scopeKey 语义)
watch(() => [props.assistant?.agentId, props.assistant?.projectId], ([agentId]) => {
  open.value = false
  everOpened.value = false
  historyOpen.value = false
  spaceOpen.value = false
  win.reset()
  if (agentId) {
    void loadComposerOptions()
    void resolveSession()
  } else {
    run.detach()
    ready.value = false
  }
}, { immediate: true })
</script>

<template>
  <div v-if="assistant" class="in-app-assistant">
    <!-- 展开:可拖动/缩放的浮窗(appear:第一次点开也要有入场,否则是硬切) -->
    <Transition name="ia-pop" appear>
      <section
        v-if="everOpened"
        v-show="open"
        ref="cardRef"
        class="ia-card"
        :class="{ 'is-max': win.maximized.value, 'is-dragging': win.dragging.value, 'is-resizing': win.resizing.value }"
        role="dialog"
        aria-label="应用助手"
      >
        <header
          class="ia-card__head"
          title="拖动可移动,双击最大化"
          @pointerdown="win.onHeaderPointerDown($event, cardRef)"
          @dblclick="onHeaderDoubleClick"
        >
          <span class="ia-grip" aria-hidden="true">
            <svg viewBox="0 0 10 16" fill="currentColor">
              <circle cx="3" cy="3" r="1.2"/><circle cx="7" cy="3" r="1.2"/>
              <circle cx="3" cy="8" r="1.2"/><circle cx="7" cy="8" r="1.2"/>
              <circle cx="3" cy="13" r="1.2"/><circle cx="7" cy="13" r="1.2"/>
            </svg>
          </span>
          <span class="ia-avatar" :class="{ 'is-streaming': streaming }" aria-hidden="true">
            <img v-if="avatarImage" :src="avatarImage" alt="" />
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
            <path d="M12 8V4H8"/>
            <rect width="16" height="12" x="4" y="8" rx="2"/>
            <path d="M2 14h2"/>
            <path d="M20 14h2"/>
            <path d="M15 13v2"/>
            <path d="M9 13v2"/>
          </svg>
          </span>
          <span class="ia-card__name" :title="titleHint">{{ title }}</span>

          <button type="button" class="ia-icon" title="历史对话" aria-label="历史对话" @click="toggleHistory">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
              <path d="M3 12a9 9 0 1 0 3-6.7M3 4v5h5"/>
              <path d="M12 7v5l3 2"/>
            </svg>
          </button>
          <button type="button" class="ia-icon" :class="{ 'is-on': spaceOpen }" title="空间:生成的文件都在这里" aria-label="空间" @click="toggleSpace">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
              <path d="M3 7a2 2 0 0 1 2-2h4l2 2h6a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z"/>
            </svg>
          </button>
          <button type="button" class="ia-icon" title="新对话" aria-label="新对话" @click="newSession">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
              <path d="M12 5v14M5 12h14"/>
            </svg>
          </button>
          <span class="ia-head__sep" aria-hidden="true"></span>
          <button type="button" class="ia-icon" :title="win.maximized.value ? '还原' : '最大化'" :aria-label="win.maximized.value ? '还原' : '最大化'" @click="win.toggleMaximize">
            <svg v-if="!win.maximized.value" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
              <path d="M8 4H4v4M16 4h4v4M8 20H4v-4M16 20h4v-4"/>
            </svg>
            <svg v-else viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
              <path d="M9 4v5H4M15 4v5h5M9 20v-5H4M15 20v-5h5"/>
            </svg>
          </button>
          <button type="button" class="ia-icon" title="收起" aria-label="收起" @click="open = false">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
              <path d="M6 6l12 12M18 6L6 18"/>
            </svg>
          </button>
        </header>

        <!-- 历史对话:独立页面,盖住卡片内容(缩放手柄 z-index 更高,仍可拉) -->
        <Transition name="ia-page">
          <AppAssistantHistory
            v-if="historyOpen"
            :project-id="spaceProjectId"
            :current-session-id="sessionId"
            @back="historyOpen = false"
            @select="switchSession"
            @new-session="newSession"
            @removed="onHistoryRemoved"
          />
        </Transition>

        <div class="ia-card__body">
          <ChatBody
            ref="bodyRef"
            :turns="turns"
            :assistant-emoji="'✦'"
            :streaming="streaming"
            :agent-id="assistant.agentId"
            :current-session-id="sessionId"
            :kb-ids="kbIds"
            :has-more="timelineHasMore"
            :loading-more="timelineLoadingMore"
            :loading="timelineLoading"
            @load-older="onLoadOlder"
          >
            <template #empty>
              <div class="ia-empty">
                <span class="ia-empty__mark" aria-hidden="true">
                  <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
                    <path d="M12 8V4H8"/>
                    <rect width="16" height="12" x="4" y="8" rx="2"/>
                    <path d="M2 14h2"/>
                    <path d="M20 14h2"/>
                    <path d="M15 13v2"/>
                    <path d="M9 13v2"/>
                  </svg>
                </span>
                <p class="ia-empty__title">我是这个应用的助手</p>
                <p class="ia-empty__hint">查应用数据、操作当前页面、整理工作区文件</p>
                <div class="ia-empty__prompts">
                  <button
                    v-for="(prompt, index) in emptyPrompts"
                    :key="prompt"
                    type="button"
                    class="ia-empty__prompt"
                    :style="{ '--ia-i': index }"
                    @click="send(prompt)"
                  >{{ prompt }}</button>
                </div>
              </div>
            </template>
          </ChatBody>
        </div>

        <footer class="ia-card__foot">
          <MessageInput
            ref="inputRef"
            :streaming="streaming"
            :can-send="canSend"
            :show-meter="false"
            :session-id="sessionId"
            :models="[]"
            :skills="skills"
            :skill-ids="skillIds"
            :kbs="kbs"
            :kb-loading="kbLoading"
            :initial-kb-ids="kbIds"
            @send="send"
            @stop="run.abort"
            @upload="uploadAttachment"
            @change-skills="onSkillsChange"
            @change-kbs="onKbsChange"
            @manage-kb="onManageKb"
          />
        </footer>

        <!-- 空间:在卡片内展开,不再以全屏浮层盖住应用 -->
        <Transition name="ia-page-up">
          <div v-if="spaceOpen" class="ia-workspace">
          <WorkspaceDrawer
            ref="workspaceDrawerRef"
            :visible="spaceOpen"
            :session-id="sessionId"
            :session-persisted="true"
            :project-id="spaceProjectId"
            :target-path="targetWorkspacePath"
            @close="spaceOpen = false; targetWorkspacePath = ''"
          />
          </div>
        </Transition>

        <!-- 四边 + 四角都能拉(窗口该有的手感);se 上保留可见斜纹作为提示 -->
        <template v-if="!win.maximized.value">
          <span class="ia-rz ia-rz--n" aria-hidden="true" @pointerdown="win.onResizePointerDown($event, cardRef, 'n')"></span>
          <span class="ia-rz ia-rz--s" aria-hidden="true" @pointerdown="win.onResizePointerDown($event, cardRef, 's')"></span>
          <span class="ia-rz ia-rz--w" aria-hidden="true" @pointerdown="win.onResizePointerDown($event, cardRef, 'w')"></span>
          <span class="ia-rz ia-rz--e" aria-hidden="true" @pointerdown="win.onResizePointerDown($event, cardRef, 'e')"></span>
          <span class="ia-rz ia-rz--nw" aria-hidden="true" @pointerdown="win.onResizePointerDown($event, cardRef, 'nw')"></span>
          <span class="ia-rz ia-rz--ne" aria-hidden="true" @pointerdown="win.onResizePointerDown($event, cardRef, 'ne')"></span>
          <span class="ia-rz ia-rz--sw" aria-hidden="true" @pointerdown="win.onResizePointerDown($event, cardRef, 'sw')"></span>
          <span
            class="ia-rz ia-rz--se ia-resize"
            title="拖动调整大小"
            aria-hidden="true"
            @pointerdown="win.onResizePointerDown($event, cardRef, 'se')"
          ></span>
        </template>
      </section>
    </Transition>

    <!-- 折叠:圆形气泡(常驻,和 baize 一样不需要顶栏开关) -->
    <Transition name="ia-fab">
      <button
        v-if="!open"
        ref="fabRef"
        type="button"
        class="ia-fab"
        :style="fabStyle"
        :title="titleHint + ' · 拖动可移动,点击打开'"
        :aria-label="title"
        @pointerdown="onFabPointerDown"
      >
        <span class="ia-fab__mark" aria-hidden="true">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
            <path d="M12 8V4H8"/>
            <rect width="16" height="12" x="4" y="8" rx="2"/>
            <path d="M2 14h2"/>
            <path d="M20 14h2"/>
            <path d="M15 13v2"/>
            <path d="M9 13v2"/>
          </svg>
        </span>
        <span class="ia-fab__text">AI助手</span>
        <span v-if="streaming" class="ia-fab__ping" aria-hidden="true"></span>
      </button>
    </Transition>
  </div>
</template>

<style scoped lang="scss">
.in-app-assistant {
  position: absolute;
  inset: 0;
  z-index: 6;
  pointer-events: none;
  transform-origin: bottom right;

  /* 这一块的动效节奏:统一从这里取,别在各处散写 duration */
  --ia-ease: var(--ease-out, cubic-bezier(0.2, 0.8, 0.2, 1));
  --ia-ease-bounce: var(--ease-bounce, cubic-bezier(0.34, 1.56, 0.64, 1));
  --ia-dur-pop: 200ms;
  --ia-dur-out: 120ms;
}

/* ---------- 折叠态:圆形气泡 ---------- */
.ia-fab {
  position: absolute;
  right: 12px;
  bottom: 12px;
  pointer-events: auto;
  touch-action: none;
  cursor: grab;

  &:active { cursor: grabbing; }
  width: auto;
  height: 42px;
  padding: 0 15px 0 13px;
  gap: 7px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border: none;
  border-radius: 999px;
  background:
    radial-gradient(120% 120% at 30% 18%, rgba(255, 255, 255, 0.3) 0%, rgba(255, 255, 255, 0) 58%),
    var(--accent-gradient, linear-gradient(135deg, #3b82f6 0%, #2563eb 100%));
  color: #ffffff;
  box-shadow:
    0 10px 24px rgba(37, 99, 235, 0.34),
    0 2px 6px rgba(15, 23, 42, 0.16),
    inset 0 1px 0 rgba(255, 255, 255, 0.3);
  transition:
    transform 220ms var(--ia-ease-bounce),
    box-shadow 160ms var(--ia-ease);

  &:hover {
    transform: translateY(-2px) scale(1.04);
    box-shadow: 0 14px 30px rgba(37, 99, 235, 0.4);
  }

  &:active { transform: scale(0.95); }

  &:focus-visible {
    outline: 2px solid var(--accent, #2563eb);
    outline-offset: 2px;
  }
}

.ia-fab__mark {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  transition: transform 220ms var(--ia-ease-bounce);

  svg {
    width: 19px;
    height: 19px;
    display: block;
  }

  /* hover 时图标轻轻抬头(不是整块缩放,细节感更足) */
  .ia-fab:hover & { transform: translateY(-1px) rotate(-6deg); }

  /* 生成中:图标自己呼吸一下,和外面的扩散圈呼应
     (:has 不支持时退化——只是没有呼吸,不影响任何功能) */
  .ia-fab:has(.ia-fab__ping) & { animation: ia-breathe 2.2s var(--ia-ease) infinite; }
}

@keyframes ia-breathe {
  0%, 100% { transform: scale(1); }
  50% { transform: scale(1.07); }
}

.ia-fab__text {
  font-size: 12.5px;
  font-weight: 600;
  letter-spacing: 0.2px;
  line-height: 1;
  white-space: nowrap;
}

/* 生成中:气泡外扩散一圈 */
.ia-fab__ping {
  position: absolute;
  inset: -4px;
  border-radius: 999px;
  border: 2px solid var(--accent, #2563eb);
  opacity: 0;
  animation: ia-ping 1.6s var(--ease-out, ease-out) infinite;
  pointer-events: none;
}

@keyframes ia-ping {
  0% { opacity: 0.55; transform: scale(0.9); }
  70% { opacity: 0; transform: scale(1.25); }
  100% { opacity: 0; transform: scale(1.25); }
}

/* ---------- 展开态:浮窗 ---------- */
.ia-card {
  position: absolute;
  pointer-events: auto;
  display: flex;
  flex-direction: column;
  overflow: hidden;
  border-radius: var(--radius-xl, 20px);
  border: 1px solid var(--ai-border-2, rgba(30, 64, 175, 0.12));
  background: var(--ai-sheet-bg, #ffffff);
  box-shadow: 0 20px 52px rgba(15, 23, 42, 0.26), var(--shadow-card, 0 1px 3px rgba(30, 64, 175, 0.06));
  /* 进出场从右下角(气泡所在处)长出来,而不是从中心放大 */
  transform-origin: 100% 100%;
  /* 拖动/缩放时不做 transition,否则跟手性很差 */
  transition: box-shadow var(--duration-fast, 140ms) var(--ease-out, ease-out);

  /* 让下面输入框的弹出菜单能以「卡片高度」为单位算最大高度(见 .ia-card__foot)。
     包内菜单是向上弹且最多 330px,在 340px 高的卡片里会被圆角裁掉顶部;
     容器查询单位 cqh 是唯一能拿到卡片高度又不加 JS 的办法。
     size 包含不影响这里:.ia-card 本来就有确定宽高,内容从不参与定尺寸。 */
  container-type: size;

  &.is-max { border-radius: 0; }

  /* 深色下纯黑投影几乎看不见,补一圈 1px 内高光把边界拉出来 */
  [data-theme='dark'] & {
    box-shadow:
      0 24px 56px rgba(0, 0, 0, 0.62),
      inset 0 1px 0 rgba(255, 255, 255, 0.05),
      var(--shadow-card, 0 1px 3px rgba(0, 0, 0, 0.4));
  }

  /**
   * 拖动/缩放期间的开销收敛。
   *
   * <p>实测(150 条消息、每帧强制布局)重排只有 ~1ms,所以真正的卡顿不在这里 ——
   * 是 useFloatingWindow 里那个指针捕获(见该文件注释)。这里只做三件不改变观感的事:
   * ① 关掉过渡;② 把 52px 的大模糊阴影换成一道紧凑投影(它在变尺寸的元素上无法缓存,
   * 每帧都要重新模糊一大圈,属于纯浪费);③ 内容区不参与命中测试,免得指针扫过
   * 消息时反复计算 hover/文本选择。
   */
  &.is-resizing,
  &.is-dragging {
    transition: none;
    box-shadow: 0 10px 24px rgba(15, 23, 42, 0.22);

    .ia-card__body,
    .ia-card__foot { pointer-events: none; }
  }
}

.ia-card__head {
  flex: none;
  display: flex;
  align-items: center;
  gap: 4px;
  padding: 8px 8px 8px 12px;
  border-bottom: 1px solid var(--ai-border-2, rgba(30, 64, 175, 0.12));
  cursor: grab;
  user-select: none;
  touch-action: none;

  /* 拖动中:抓手闭上,并禁掉子元素的选择 */
  .ia-card.is-dragging & { cursor: grabbing; }

  /* 按钮上不要显示移动光标 */
  .ia-icon { cursor: pointer; }
}

.ia-grip {
  flex: none;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 12px;
  height: 20px;
  margin-right: 2px;
  color: var(--ai-text3, #94a3b8);
  opacity: 0.7;
  transition: opacity var(--duration-fast, 140ms) var(--ease-out, ease-out);

  svg { width: 8px; height: 14px; display: block; }

  .ia-card__head:hover & { opacity: 1; }
}

.ia-avatar {
  position: relative;
  flex: none;
  width: 22px;
  height: 22px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border-radius: 7px;
  color: #ffffff;
  background:
    radial-gradient(120% 120% at 30% 18%, rgba(255, 255, 255, 0.3) 0%, rgba(255, 255, 255, 0) 58%),
    var(--accent-gradient, linear-gradient(135deg, #3b82f6 0%, #2563eb 100%));
  box-shadow:
    inset 0 1px 0 rgba(255, 255, 255, 0.28),
    0 1px 3px rgba(37, 99, 235, 0.28);

  svg {
    width: 13px;
    height: 13px;
    display: block;
  }

  img {
    width: 100%;
    height: 100%;
    object-fit: cover;
    border-radius: 7px;
    display: block;
  }

  /* 生成中:头像外圈一圈呼吸环(头部只有一个静态标题,这是最轻的「它在干活」暗示) */
  &.is-streaming::after {
    content: '';
    position: absolute;
    inset: -3px;
    border-radius: 9px;
    border: 1.5px solid var(--accent, #2563eb);
    opacity: 0;
    animation: ia-avatar-pulse 1.5s var(--ia-ease) infinite;
    pointer-events: none;
  }
}

@keyframes ia-avatar-pulse {
  0% { opacity: 0.5; transform: scale(0.94); }
  70% { opacity: 0; transform: scale(1.16); }
  100% { opacity: 0; transform: scale(1.16); }
}

/**
 * 窄卡片(≤340px)时把头部收紧:图标 26→24、间距 4→3、分隔线内缩。
 * 卡片本身就是 size container(见 .ia-card 的 container-type),
 * 所以能用容器查询跟着「用户拉成多宽」变,而不是跟视口变。
 */
@container (max-height: 430px) {
  .ia-empty { padding: 12px 14px; }

  .ia-empty__mark {
    width: 32px;
    height: 32px;
    margin-bottom: 6px;

    svg { width: 17px; height: 17px; }
  }

  .ia-empty__title { margin-bottom: 2px; font-size: 12.5px; }

  .ia-empty__hint { margin-bottom: 8px; font-size: 11px; }

  .ia-empty__prompts { gap: 5px; }

  .ia-empty__prompt { padding-top: 6px; padding-bottom: 6px; }
}

/* 更矮(≤380px 高)时优先级让步:提示语先让位,保住「标题 + 三条建议」不被裁掉 */
@container (max-height: 380px) {
  .ia-empty__hint { display: none; }

  .ia-empty__mark {
    width: 28px;
    height: 28px;
    margin-bottom: 5px;

    svg { width: 15px; height: 15px; }
  }

  .ia-empty__prompts { gap: 4px; }
}

@container (max-width: 340px) {
  .ia-card__head { gap: 3px; padding-right: 6px; }

  .ia-icon {
    width: 24px;
    height: 24px;

    svg { width: 14px; height: 14px; }
  }

  .ia-head__sep { margin: 0 1px; }
}

/* 内容操作(历史/空间/新对话)与窗口操作(最大化/收起)之间的一条淡分隔 */
.ia-head__sep {
  flex: none;
  width: 1px;
  height: 14px;
  margin: 0 3px;
  border-radius: 1px;
  background: var(--ai-border-2, rgba(30, 64, 175, 0.12));
}

.ia-card__name {
  flex: 1;
  min-width: 0;
  padding-right: 4px;
  font-size: 12.5px;
  font-weight: 600;
  color: var(--ai-text, #0f172a);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.ia-icon {
  flex: none;
  width: 26px;
  height: 26px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  padding: 0;
  border: none;
  border-radius: var(--radius-sm, 8px);
  background: transparent;
  color: var(--ai-text3, #64748b);
  transition:
    background-color var(--duration-fast, 140ms) var(--ease-out, ease-out),
    color var(--duration-fast, 140ms) var(--ease-out, ease-out),
    transform 130ms var(--ia-ease);

  svg { width: 15px; height: 15px; }

  /* 按压给一点点回弹:纯色块按钮没有这个就会显得「按不到」 */
  &:active { transform: scale(0.9); }

  &:hover {
    background: var(--ai-hover, rgba(37, 99, 235, 0.06));
    color: var(--accent, #2563eb);
  }

  &.is-on {
    background: var(--accent-weak, rgba(37, 99, 235, 0.1));
    color: var(--accent, #2563eb);
  }

  &:focus-visible {
    outline: 2px solid var(--accent, #2563eb);
    outline-offset: 1px;
  }
}

/* SDK 的 .chat-body 靠 flex:1 + min-height:0 收高,父级必须是 flex 列,
   否则它被内容撑开、超出又被这里的 overflow:hidden 裁掉 → 永远滚不动 */
.ia-card__body {
  flex: 1;
  min-height: 0;
  overflow: hidden;
  display: flex;
  flex-direction: column;

  :deep(.chat-body) {
    flex: 1;
    min-height: 0;
    overscroll-behavior: contain;

    /* 默认滚动条又粗又亮,是这一块「不够精致」最明显的地方。
       走 webkit 伪元素(桌面端是 Chrome/Electron),不写 scrollbar-width ——
       两者同时写会让伪元素样式失效。 */
    &::-webkit-scrollbar { width: 8px; height: 8px; }
    &::-webkit-scrollbar-track { background: transparent; }
    &::-webkit-scrollbar-thumb {
      border: 2px solid transparent;
      border-radius: 999px;
      background-clip: content-box;
      background-color: var(--ai-border-3, rgba(30, 64, 175, 0.18));
      transition: background-color 160ms var(--ia-ease);
    }
    &:hover::-webkit-scrollbar-thumb {
      background-color: var(--ai-text3, #94a3b8);
    }
  }
}

.ia-card__foot {
  flex: none;
  border-top: 1px solid var(--ai-border-2, rgba(30, 64, 175, 0.12));

  /* 应用助手的模型是应用固定的,「默认模型」这类选择器对它没有意义。
     compact 只能关掉技能/知识库,模型胶囊没有开关 —— 这里按包内类名隐藏;
     包以后若提供显式 prop,应换成 prop(类名变更时最差退回显示,不影响功能)。 */
  :deep(.agent-pick) { display: none; }

  /* 卡片只有 300–360px:技能/知识库的按钮文案会让工具栏溢出,收成纯图标,
     标题(title)仍带说明,hover 就能看到是什么 */
  :deep(.tool-btn__text),
  :deep(.tool-btn__chev) { display: none; }

  /* 包内的菜单是按「宽屏 absolute + 300px 固定宽」写的,在卡片里会被圆角裁掉。
     把 .tool-btn 的定位摘掉,让菜单相对整行(bar)定位,宽度跟着卡片走。 */
  :deep(.chat-input__bar) { position: relative; }
  :deep(.tool-btn) { position: static; }

  :deep(.skill-pick__menu),
  :deep(.kb-pick__menu) {
    left: 0;
    right: 0;
    width: auto;
    max-width: none;
    /* 58cqh = 卡片高度的 58%:340px 的最小卡片也装得下,松手后不裁顶 */
    max-height: min(320px, 58cqh);
  }
}

/* 空间:铺满卡片(在 info 层之下,不盖住头部按钮) */
.ia-workspace {
  position: absolute;
  left: 0;
  right: 0;
  top: 43px;
  bottom: 0;
  z-index: 3;
  background: var(--ai-sheet-bg, #ffffff);

  /* 包内抽屉是「固定浮层 + 遮罩」的形态:这里把它改成卡片内的一块,
     与 ChatView 里把工作区抽屉停靠进侧栏的写法保持一致(包升级后类名若变,
     最差退化回浮层,不影响功能)。 */
  :deep(.ws-drawer) {
    position: absolute !important;
    inset: 0 !important;
    width: 100% !important;
    height: 100% !important;
    transform: none !important;
    box-shadow: none !important;
    border: none !important;
    border-radius: 0 !important;
    z-index: auto !important;
  }

  :deep(.ws-drawer-mask) { display: none !important; }
}

/* ---------- 空态 ---------- */
.ia-empty {
  height: 100%;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 0;
  padding: 22px 20px;
  text-align: center;
}

@keyframes ia-pop-in {
  from { opacity: 0; transform: scale(0.82); }
  to { opacity: 1; transform: none; }
}

@keyframes ia-rise {
  from { opacity: 0; transform: translateY(7px); }
  to { opacity: 1; transform: none; }
}

.ia-empty__mark {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 40px;
  height: 40px;
  /* backwards:动画结束后把 transform/opacity 交回元素自身,否则 hover 的位移会被冻住 */
  animation: ia-pop-in 420ms var(--ia-ease-bounce) backwards;
  margin-bottom: 10px;
  border-radius: 12px;
  color: #ffffff;
  background:
    radial-gradient(120% 120% at 30% 18%, rgba(255, 255, 255, 0.3) 0%, rgba(255, 255, 255, 0) 58%),
    var(--accent-gradient, linear-gradient(135deg, #3b82f6 0%, #2563eb 100%));
  box-shadow: 0 6px 16px rgba(37, 99, 235, 0.28), inset 0 1px 0 rgba(255, 255, 255, 0.28);

  svg { width: 20px; height: 20px; }
}

.ia-empty__title {
  margin: 0 0 4px;
  font-size: 13px;
  font-weight: 600;
  color: var(--ai-text, #0f172a);
  animation: ia-rise 340ms var(--ia-ease) 60ms backwards;
}

.ia-empty__hint {
  margin: 0 0 14px;
  max-width: 26ch;
  font-size: 11.5px;
  line-height: 1.7;
  color: var(--ai-text3, #94a3b8);
  /* 两行时让两行长度接近,不要出现末尾孤字 */
  text-wrap: pretty;
  animation: ia-rise 340ms var(--ia-ease) 100ms backwards;
}

.ia-empty__prompts {
  display: flex;
  flex-direction: column;
  gap: 6px;
  width: 100%;
  max-width: 260px;
}

.ia-empty__prompt {
  position: relative;
  padding: 8px 26px 8px 12px;
  border: 1px solid var(--ai-border-2, rgba(30, 64, 175, 0.12));
  border-radius: 10px;
  background: var(--ai-sheet-bg, #ffffff);
  box-shadow: 0 1px 2px rgba(15, 23, 42, 0.04);
  font-size: 12px;
  font-weight: 500;
  color: var(--ai-text, #0f172a);
  text-align: left;
  cursor: pointer;
  /* 依次错峰出现(0/45/90ms),像三条建议被一条条摆上来 */
  animation: ia-rise 320ms var(--ia-ease) calc(140ms + var(--ia-i, 0) * 45ms) backwards;
  transition:
    background-color var(--duration-fast, 140ms) var(--ease-out, ease-out),
    border-color var(--duration-fast, 140ms) var(--ease-out, ease-out),
    color var(--duration-fast, 140ms) var(--ease-out, ease-out),
    transform 160ms var(--ia-ease);

  /* 右侧箭头:平时藏起来,hover 时轻轻推出来 */
  &::after {
    content: '→';
    position: absolute;
    top: 50%;
    right: 10px;
    font-size: 11px;
    color: currentColor;
    opacity: 0.28;
    transform: translate(0, -50%);
    transition: opacity 160ms var(--ia-ease), transform 160ms var(--ia-ease);
  }

  &:hover {
    background: var(--accent-weak, rgba(37, 99, 235, 0.1));
    border-color: var(--accent-border, rgba(37, 99, 235, 0.28));
    color: var(--accent, #2563eb);
    transform: translateX(2px);
    box-shadow: 0 4px 12px rgba(37, 99, 235, 0.14);

    &::after { opacity: 0.85; transform: translate(2px, -50%); }
  }

  &:active { transform: translateX(1px) scale(0.995); }
}

/* ---------- 缩放把手 ---------- */
/* 缩放热区:四边 6px 细条 + 四角 16px;只有指针落在上面才接管 */
.ia-rz {
  position: absolute;
  z-index: 6;
  touch-action: none;
  background: transparent;
}

.ia-rz--n { top: 0; left: 18px; right: 18px; height: 6px; cursor: ns-resize; }
.ia-rz--s { bottom: 0; left: 18px; right: 18px; height: 6px; cursor: ns-resize; }
.ia-rz--w { left: 0; top: 18px; bottom: 18px; width: 6px; cursor: ew-resize; }
.ia-rz--e { right: 0; top: 18px; bottom: 18px; width: 6px; cursor: ew-resize; }

.ia-rz--nw { top: 0; left: 0; width: 18px; height: 18px; cursor: nwse-resize; }
.ia-rz--ne { top: 0; right: 0; width: 18px; height: 18px; cursor: nesw-resize; }
.ia-rz--sw { bottom: 0; left: 0; width: 18px; height: 18px; cursor: nesw-resize; }

/* 右下角:热区 + 看得见的三道斜纹(圆角是 20px,所以往里让 6px 才不会被裁掉) */
.ia-rz--se {
  right: 6px;
  bottom: 6px;
  width: 20px;
  height: 20px;
  border-radius: 6px;
  cursor: nwse-resize;
  opacity: 0.8;
  background-image:
    linear-gradient(135deg, transparent 0 46%, var(--ai-border-3, rgba(30, 64, 175, 0.34)) 46% 54%, transparent 54%),
    linear-gradient(135deg, transparent 0 66%, var(--ai-border-3, rgba(30, 64, 175, 0.34)) 66% 74%, transparent 74%),
    linear-gradient(135deg, transparent 0 86%, var(--ai-border-3, rgba(30, 64, 175, 0.34)) 86% 94%, transparent 94%);
  transition:
    background-color var(--duration-fast, 140ms) var(--ease-out, ease-out),
    opacity var(--duration-fast, 140ms) var(--ease-out, ease-out);

  &:hover {
    opacity: 1;
    background-color: var(--accent-weak, rgba(37, 99, 235, 0.1));
    background-image:
      linear-gradient(135deg, transparent 0 46%, var(--accent, #2563eb) 46% 54%, transparent 54%),
      linear-gradient(135deg, transparent 0 66%, var(--accent, #2563eb) 66% 74%, transparent 74%),
      linear-gradient(135deg, transparent 0 86%, var(--accent, #2563eb) 86% 94%, transparent 94%);
  }
}

/* ============================================================
   动效
   节奏统一走 --ia-dur-* / --ia-ease*:
   打开慢一点、带一点回弹(bounce),关闭更快、干脆(ease-out)。
   关闭比打开快是「不拖沓」的关键 —— 两者同速会显得迟钝。
   ============================================================ */

/* 卡片:从右下角(气泡所在处)长出来 */
.ia-pop-enter-active {
  transition:
    opacity 160ms var(--ia-ease),
    transform var(--ia-dur-pop) var(--ia-ease-bounce);
  will-change: transform, opacity;
}

.ia-pop-leave-active {
  transition:
    opacity var(--ia-dur-out) var(--ia-ease),
    transform var(--ia-dur-out) var(--ia-ease);
}

.ia-pop-enter-from {
  opacity: 0;
  transform: scale(0.965) translateY(8px);
}

.ia-pop-leave-to {
  opacity: 0;
  transform: scale(0.985) translateY(4px);
}

/* 气泡:弹回来(卡片收起时它才出现,所以更像「收进气泡」) */
.ia-fab-enter-active {
  transition:
    opacity 150ms var(--ia-ease),
    transform var(--ia-dur-pop) var(--ia-ease-bounce);
}

.ia-fab-leave-active {
  transition:
    opacity 100ms var(--ia-ease),
    transform 100ms var(--ia-ease);
}

.ia-fab-enter-from {
  opacity: 0;
  transform: scale(0.72);
}

.ia-fab-leave-to {
  opacity: 0;
  transform: scale(0.86);
}

/* 历史页:从右侧推进来(它是「翻到另一页」,不是弹层) */
.ia-page-enter-active {
  transition:
    opacity 150ms var(--ia-ease),
    transform 190ms var(--ia-ease);
}

.ia-page-leave-active {
  transition:
    opacity 110ms var(--ia-ease),
    transform 110ms var(--ia-ease);
}

.ia-page-enter-from {
  opacity: 0;
  transform: translateX(12px);
}

.ia-page-leave-to {
  opacity: 0;
  transform: translateX(6px);
}

/* 空间面板:从下沿升起来 */
.ia-page-up-enter-active {
  transition:
    opacity 150ms var(--ia-ease),
    transform 190ms var(--ia-ease);
}

.ia-page-up-leave-active {
  transition:
    opacity 110ms var(--ia-ease),
    transform 110ms var(--ia-ease);
}

.ia-page-up-enter-from {
  opacity: 0;
  transform: translateY(12px);
}

.ia-page-up-leave-to {
  opacity: 0;
  transform: translateY(6px);
}

/* 晕动症:一律几乎不动(功能不变,只是没有位移/缩放/呼吸) */
@media (prefers-reduced-motion: reduce) {
  .in-app-assistant *,
  .in-app-assistant *::before,
  .in-app-assistant *::after {
    animation-duration: 1ms !important;
    animation-iteration-count: 1 !important;
    transition-duration: 1ms !important;
  }
}
</style>

<!--
  拖动/缩放期间的光标与选择锁定。
  必须是全局规则:指针在拖的过程中会离开卡片(甚至压在 iframe 上),只给卡片内的
  子元素写 cursor 会在边缘抖动;<html> 上的类由 useFloatingWindow 维护,松手即摘。
-->
<style lang="scss">
html.is-ia-dragging,
html.is-ia-dragging * {
  cursor: var(--ia-drag-cursor, grabbing) !important;
  user-select: none !important;
}
</style>
