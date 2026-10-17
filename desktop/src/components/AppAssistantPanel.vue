<script setup>
import { computed, ref, watch } from 'vue'
import { ChatBody, MessageInput, toast } from '@agenthub-cloud/ui'
import { useChatRun } from '../composables/useChatRun'
import { assistantClientTools } from '../lib/chatClient'
import { listSession } from '../api/session'
import { genId } from '../utils/id'

/**
 * 应用内助手浮窗(桌面端特有组件)。
 *
 * <p>协议与聊天 UI 都来自私有包(`@agenthub-cloud/chat` / `@agenthub-cloud/ui`),
 * 这里只做端内组装 —— 与 CLAUDE.md 的「协议/UI 变更改包发版,不要在端内重写」一致。
 *
 * <p>助手上下文由 `openApp` 下发(`assistant`: agentId / projectId / sessionType)。
 * **会话按运行项目隔离**:同一个使用者在一个应用下的历史会话都在
 * `projectId` 这个运行项目里,互相之间与主聊天完全分开。
 *
 * <p>不做技能/知识库/模型选择器:助手是应用固定的一个智能体,让使用者做选择
 * 只会把他绕进平台概念里。
 */
const props = defineProps({
  /** openApp 下发的助手上文;null 表示该应用没有助手,面板不渲染 */
  assistant: { type: Object, default: null },
  visible: { type: Boolean, default: false }
})
const emit = defineEmits(['close'])

const run = useChatRun({ clientTools: assistantClientTools })
const sessionId = ref('')
const bodyRef = ref(null)
const ready = ref(false)

const turns = run.turns
const streaming = computed(() => run.status.value === 'streaming')
const canSend = computed(() => ready.value && !streaming.value)
const title = computed(() => props.assistant?.agentName || '应用助手')
const emoji = computed(() => props.assistant?.icon || '🤖')

/**
 * 解析会话:复用该运行项目下最近的会话;没有就开一个新的。
 *
 * <p>只按 projectId 过滤,**不按 sessionType**:后端 /ai/chat/run 目前没有接收
 * sessionType 的字段(ChatRunService 建会话时传的是 null,落库是默认的 chat),
 * 按它过滤会永远查不到。
 *
 * <p>这不影响正确性:运行项目是助手专用的(project_type=application_runtime,
 * 不进用户的项目列表,UI 也拿不到它的 id),所以 projectId 本身就是隔离边界 ——
 * 这个项目下的会话必然都是助手会话。等以后有了「正式态」(非预览)入口、
 * 后端也接收 sessionType 时,再把类型过滤加回来。
 */
async function resolveSession() {
  const ctx = props.assistant
  if (!ctx?.agentId || !ctx?.projectId) return
  ready.value = false
  let sid = ''
  try {
    const res = await listSession({
      pageNum: 1,
      pageSize: 1,
      projectId: ctx.projectId
    })
    const rows = Array.isArray(res?.rows) ? res.rows : []
    sid = rows[0]?.sessionId || ''
  } catch (error) {
    // 查不到历史不该挡住新会话:退化成新开一个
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
}

/** 新开一段对话(历史仍在这个运行项目里,只是换一条会话线)。 */
async function newSession() {
  run.detach()
  sessionId.value = genId()
  ready.value = false
  try {
    // 不 recover:新会话没有历史,直接订阅即可
    await run.watchSession(sessionId.value)
    ready.value = true
  } catch (error) {
    toast(error?.msg || '应用助手连接失败')
  }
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

watch(() => [props.visible, props.assistant?.agentId, props.assistant?.projectId], ([visible, agentId]) => {
  if (visible && agentId) {
    void resolveSession()
  } else {
    run.detach()
    ready.value = false
  }
}, { immediate: true })
</script>

<template>
  <section v-if="assistant" class="app-assistant" aria-label="应用助手">
    <header class="app-assistant__head">
      <span class="app-assistant__emoji">{{ emoji }}</span>
      <span class="app-assistant__name" :title="title">{{ title }}</span>
      <button type="button" class="app-assistant__btn" title="新开一段对话" @click="newSession">新对话</button>
      <button type="button" class="app-assistant__btn" title="收起助手" @click="emit('close')">收起</button>
    </header>

    <div class="app-assistant__body">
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

    <footer class="app-assistant__foot">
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
</template>

<style scoped lang="scss">
.app-assistant {
  display: flex;
  flex-direction: column;
  min-height: 0;
  height: 100%;
  background: var(--bg-elevated, #ffffff);
  border-top: 1px solid var(--accent-border, #e5eaf3);
}

.app-assistant__head {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 12px;
  border-bottom: 1px solid var(--accent-border, #e5eaf3);
  flex: none;
}

.app-assistant__emoji {
  font-size: 15px;
  line-height: 1;
}

.app-assistant__name {
  flex: 1;
  min-width: 0;
  font-size: 13px;
  font-weight: 600;
  color: var(--text-primary, #0f172a);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.app-assistant__btn {
  flex: none;
  padding: 3px 8px;
  font-size: 12px;
  color: var(--text-secondary, #475569);
  background: transparent;
  border: 1px solid var(--accent-border, #e5eaf3);
  border-radius: 6px;
  cursor: pointer;

  &:hover {
    color: var(--text-primary, #0f172a);
    border-color: var(--accent, #165dff);
  }
}

.app-assistant__body {
  flex: 1;
  min-height: 0;
  overflow: hidden;
}

.app-assistant__foot {
  flex: none;
  border-top: 1px solid var(--accent-border, #e5eaf3);
}
</style>
