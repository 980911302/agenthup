<script setup>
import { computed, ref, watch } from 'vue'
import { ChatBody, MessageInput, WorkspaceDrawer, toast } from '@agenthub-cloud/ui'
import { useChatRun } from '../composables/useChatRun'
import { assistantClientTools } from '../lib/chatClient'
import { listSession } from '../api/session'
import { genId } from '../utils/id'

/**
 * 应用内助手 —— **浮在应用页面上**,不是侧栏里的一块。
 *
 * <p>形态对齐 baize 的 `AppAssistant`:它是 iframe 的兄弟节点,只要应用配了助手就常驻,
 * 不需要在顶栏放一个开关。折叠时是一个圆形气泡,展开是压在应用右下角的卡片。
 *
 * <p>协议与聊天 UI 都来自私有包(`@agenthub-cloud/chat` / `@agenthub-cloud/ui`),
 * 这里只做端内组装 —— 与 CLAUDE.md 的「协议/UI 变更改包发版,不要在端内重写」一致。
 *
 * <p>助手上文由 `openApp` 下发(`assistant`: agentId / projectId / sessionType)。
 * **会话按运行项目隔离**:同一使用者在这个应用下的历史会话都在 `projectId` 里,
 * 与主聊天、与别人的助手完全分开。
 *
 * <p>不做技能/知识库/模型选择器:助手是应用固定的一个智能体。
 */
const props = defineProps({
  /** openApp 下发的助手上文;null 表示该应用没有助手,组件不渲染 */
  assistant: { type: Object, default: null }
})

const run = useChatRun({ clientTools: assistantClientTools })
const sessionId = ref('')
const bodyRef = ref(null)
const ready = ref(false)

/** 展开/折叠(组件自己管,父级不需要开关) */
const open = ref(false)
/** 该运行项目下的历史会话(按更新时间倒序) */
const history = ref([])
const historyOpen = ref(false)
/** 空间抽屉:助手自己的运行工作区 */
const spaceOpen = ref(false)

const turns = run.turns
const streaming = computed(() => run.status.value === 'streaming')
const canSend = computed(() => ready.value && !streaming.value)
const title = computed(() => props.assistant?.agentName || '应用助手')
const emoji = computed(() => props.assistant?.icon || '🤖')
const spaceProjectId = computed(() => props.assistant?.projectId ?? null)

/** 展开/收起历史;展开时重拉一次,免得列表过期 */
function toggleHistory() {
  historyOpen.value = !historyOpen.value
  if (historyOpen.value) void loadHistory()
}

/** 读该运行项目下的历史会话(最近 30 条) */
async function loadHistory() {
  const ctx = props.assistant
  if (!ctx?.projectId) return
  try {
    const res = await listSession({ pageNum: 1, pageSize: 30, projectId: ctx.projectId })
    history.value = (Array.isArray(res?.rows) ? res.rows : []).filter(row => row?.sessionId)
  } catch (error) {
    history.value = []
  }
}

/**
 * 解析会话:复用该运行项目下最近的会话;没有就开一个新的。
 *
 * <p>只按 projectId 过滤,**不按 sessionType**:后端 /ai/chat/run 目前没有接收
 * sessionType 的字段(建会话时传的是 null,落库是默认的 chat),按它过滤会永远查不到。
 * 这不影响正确性:运行项目是助手专用的,projectId 本身就是隔离边界。
 */
async function resolveSession() {
  const ctx = props.assistant
  if (!ctx?.agentId || !ctx?.projectId) return
  ready.value = false
  let sid = ''
  try {
    const res = await listSession({ pageNum: 1, pageSize: 1, projectId: ctx.projectId })
    const rows = Array.isArray(res?.rows) ? res.rows : []
    sid = rows[0]?.sessionId || ''
  } catch (error) {
    sid = ''
  }
  sessionId.value = sid || genId()
  try {
    await run.recoverSession(sessionId.value)
    await run.watchSession(sessionId.value)
    ready.value = true
  } catch (error) {
    ready.value = false
    toast(error?.msg || '应用助手连接失败')
  }
  void loadHistory()
}

/** 切到某条历史会话 */
async function switchSession(id) {
  if (!id || id === sessionId.value) {
    historyOpen.value = false
    return
  }
  historyOpen.value = false
  run.detach()
  ready.value = false
  sessionId.value = id
  try {
    await run.recoverSession(id)
    await run.watchSession(id)
    ready.value = true
  } catch (error) {
    toast(error?.msg || '打开历史会话失败')
  }
}

/** 新开一段对话(历史仍在这个运行项目里) */
async function newSession() {
  historyOpen.value = false
  run.detach()
  sessionId.value = genId()
  ready.value = false
  try {
    await run.watchSession(sessionId.value)
    ready.value = true
  } catch (error) {
    toast(error?.msg || '应用助手连接失败')
  }
  void loadHistory()
}

/** 历史条目文案:没标题的给个可辨认的占位 */
function historyLabel(row) {
  return (row?.title || '').trim() || '未命名对话'
}

/** 时间只到分钟,够用来辨认「哪一次」 */
function historyTime(row) {
  const raw = row?.updateTime || row?.createTime
  if (!raw) return ''
  const text = String(raw).replace('T', ' ')
  return text.length >= 16 ? text.slice(0, 16) : text
}

async function send(data) {
  if (!canSend.value) return
  const text = typeof data === 'string' ? data : (data?.content || '')
  if (!text.trim()) return
  await run.send(text, {
    sessionId: sessionId.value,
    // 应用助手是固定的:不接受使用者切换,也不带技能/知识库
    agentId: props.assistant.agentId,
    projectId: props.assistant.projectId,
    message: text,
    skillIds: [],
    kbIds: []
  })
  bodyRef.value?.scrollToBottom?.(true)
}

// 换应用/换助手 → 收起并重新解析(对齐 baize 的 scopeKey = appId:mode:epoch 语义)
watch(() => [props.assistant?.agentId, props.assistant?.projectId], ([agentId]) => {
  open.value = false
  historyOpen.value = false
  if (agentId) {
    void resolveSession()
  } else {
    run.detach()
    ready.value = false
  }
}, { immediate: true })
</script>

<template>
  <div v-if="assistant" class="in-app-assistant">
    <!-- 展开:压在应用右下角的卡片 -->
    <Transition name="ia-pop">
      <section v-if="open" class="ia-card" role="dialog" aria-label="应用助手">
        <header class="ia-card__head">
          <span class="ia-card__emoji" aria-hidden="true">{{ emoji }}</span>
          <span class="ia-card__name" :title="title">{{ title }}</span>

          <button type="button" class="ia-icon" title="历史对话" aria-label="历史对话" @click="toggleHistory">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
              <path d="M3 12a9 9 0 1 0 3-6.7M3 4v5h5"/>
              <path d="M12 7v5l3 2"/>
            </svg>
          </button>
          <button type="button" class="ia-icon" title="空间:生成的文件都在这里" aria-label="空间" @click="spaceOpen = true">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
              <path d="M3 7a2 2 0 0 1 2-2h4l2 2h6a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z"/>
            </svg>
          </button>
          <button type="button" class="ia-icon" title="新对话" aria-label="新对话" @click="newSession">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
              <path d="M12 5v14M5 12h14"/>
            </svg>
          </button>
          <button type="button" class="ia-icon" title="收起" aria-label="收起" @click="open = false">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
              <path d="M6 6l12 12M18 6L6 18"/>
            </svg>
          </button>
        </header>

        <!-- 历史对话 -->
        <div v-if="historyOpen" class="ia-history">
          <div v-if="!history.length" class="ia-history__empty">还没有历史对话</div>
          <button
            v-for="row in history"
            :key="row.sessionId"
            type="button"
            class="ia-history__item"
            :class="{ 'is-current': row.sessionId === sessionId }"
            @click="switchSession(row.sessionId)"
          >
            <span class="ia-history__title">{{ historyLabel(row) }}</span>
            <span class="ia-history__time">{{ historyTime(row) }}</span>
          </button>
        </div>

        <div class="ia-card__body">
          <ChatBody
            ref="bodyRef"
            :turns="turns"
            :assistant-emoji="emoji"
            :streaming="streaming"
            :agent-id="assistant.agentId"
            :current-session-id="sessionId"
            :kb-ids="[]"
          />
        </div>

        <footer class="ia-card__foot">
          <MessageInput
            :streaming="streaming"
            :can-send="canSend"
            :show-meter="false"
            :session-id="sessionId"
            :models="[]"
            :skills="[]"
            :kbs="[]"
            :skill-ids="[]"
            :kb-ids="[]"
            @send="send"
            @stop="run.abort"
          />
        </footer>
      </section>
    </Transition>

    <!-- 折叠:圆形气泡(常驻,和 baize 一样不需要顶栏开关) -->
    <Transition name="ia-pop">
      <button
        v-if="!open"
        type="button"
        class="ia-fab"
        :title="title"
        :aria-label="title"
        @click="open = true"
      >
        <span class="ia-fab__emoji" aria-hidden="true">{{ emoji }}</span>
        <span v-if="streaming" class="ia-fab__ping" aria-hidden="true"></span>
      </button>
    </Transition>

    <!-- 助手自己的运行空间:生成的文件、截图都在这里 -->
    <WorkspaceDrawer
      :visible="spaceOpen"
      :session-id="sessionId"
      :session-persisted="true"
      :project-id="spaceProjectId"
      @close="spaceOpen = false"
    />
  </div>
</template>

<style scoped lang="scss">
/* 容器只占右下角:不挡应用,也不参与应用布局 */
.in-app-assistant {
  position: absolute;
  right: 12px;
  bottom: 12px;
  z-index: 6;
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 8px;
  /* 从右下角展开,视觉上像是从气泡里长出来 */
  transform-origin: bottom right;
}

/* ---------- 折叠态:圆形气泡 ---------- */
.ia-fab {
  position: relative;
  width: 46px;
  height: 46px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  padding: 0;
  border: none;
  border-radius: 50%;
  background: var(--accent-gradient, linear-gradient(135deg, #3b82f6 0%, #2563eb 100%));
  color: #ffffff;
  cursor: pointer;
  box-shadow: 0 8px 22px rgba(37, 99, 235, 0.34);
  transition:
    transform var(--duration-fast, 140ms) var(--ease-out, ease-out),
    box-shadow var(--duration-fast, 140ms) var(--ease-out, ease-out);

  &:hover {
    transform: translateY(-1px) scale(1.05);
    box-shadow: 0 10px 26px rgba(37, 99, 235, 0.42);
  }

  &:active {
    transform: scale(0.95);
  }

  &:focus-visible {
    outline: 2px solid var(--accent, #2563eb);
    outline-offset: 2px;
  }
}

.ia-fab__emoji {
  font-size: 20px;
  line-height: 1;
}

/* 生成中:气泡外扩散一圈,提示「它在干活」 */
.ia-fab__ping {
  position: absolute;
  inset: -4px;
  border-radius: 50%;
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

/* ---------- 展开态:浮卡 ---------- */
.ia-card {
  width: min(360px, calc(100vw - 340px));
  min-width: 280px;
  height: min(540px, 70vh);
  display: flex;
  flex-direction: column;
  overflow: hidden;
  border-radius: var(--radius-xl, 20px);
  border: 1px solid var(--ai-border-2, rgba(30, 64, 175, 0.12));
  background: var(--ai-sheet-bg, #ffffff);
  box-shadow: 0 20px 52px rgba(15, 23, 42, 0.26), var(--shadow-card, 0 1px 3px rgba(30, 64, 175, 0.06));
}

.ia-card__head {
  flex: none;
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 8px 8px 8px 12px;
  border-bottom: 1px solid var(--ai-border-2, rgba(30, 64, 175, 0.12));
}

.ia-card__emoji {
  font-size: 15px;
  line-height: 1;
}

.ia-card__name {
  flex: 1;
  min-width: 0;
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
  cursor: pointer;
  transition:
    background-color var(--duration-fast, 140ms) var(--ease-out, ease-out),
    color var(--duration-fast, 140ms) var(--ease-out, ease-out);

  svg { width: 15px; height: 15px; }

  &:hover {
    background: var(--ai-hover, rgba(37, 99, 235, 0.06));
    color: var(--accent, #2563eb);
  }

  &:focus-visible {
    outline: 2px solid var(--accent, #2563eb);
    outline-offset: 1px;
  }
}

.ia-card__body {
  flex: 1;
  min-height: 0;
  overflow: hidden;
}

.ia-card__foot {
  flex: none;
  border-top: 1px solid var(--ai-border-2, rgba(30, 64, 175, 0.12));
}

/* ---------- 历史对话 ---------- */
.ia-history {
  flex: none;
  max-height: 38%;
  overflow-y: auto;
  border-bottom: 1px solid var(--ai-border-2, rgba(30, 64, 175, 0.12));
  background: var(--ai-card-off, #f7faff);
}

.ia-history__empty {
  padding: 12px;
  font-size: 12px;
  text-align: center;
  color: var(--ai-text3, #94a3b8);
}

.ia-history__item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  width: 100%;
  padding: 7px 12px;
  border: none;
  border-bottom: 1px solid var(--ai-border-1, rgba(30, 64, 175, 0.06));
  background: transparent;
  cursor: pointer;
  text-align: left;
  transition: background-color var(--duration-fast, 140ms) var(--ease-out, ease-out);

  &:hover { background: var(--ai-hover, rgba(37, 99, 235, 0.06)); }

  &.is-current {
    background: var(--accent-weak, rgba(37, 99, 235, 0.1));
  }
}

.ia-history__title {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 12px;
  color: var(--ai-text, #0f172a);
}

.ia-history__time {
  flex: none;
  font-size: 11px;
  color: var(--ai-text3, #94a3b8);
}

/* ---------- 动效:从气泡位置展开 ---------- */
.ia-pop-enter-active,
.ia-pop-leave-active {
  transition:
    opacity var(--duration-fast, 140ms) var(--ease-out, ease-out),
    transform var(--duration-base, 220ms) var(--ease-bounce, cubic-bezier(0.34, 1.56, 0.64, 1));
}

.ia-pop-enter-from,
.ia-pop-leave-to {
  opacity: 0;
  transform: translateY(8px) scale(0.94);
}
</style>
