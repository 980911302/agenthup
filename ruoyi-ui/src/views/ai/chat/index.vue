<template>
  <div class="chat-page ah-scope">
    <!-- 左侧会话列表 -->
    <SessionSidebar
      :sessions="rootSessions"
      :current-session-id="conversationId"
      :loading="sessionLoading"
      :streaming="streaming"
      :collapsed="sidebarCollapsed"
      active-nav="chat"
      :projects="projects"
      :project-sessions="projectSessions"
      :expanded-project-ids="expandedProjectIds"
      :show-app-entries="false"
      :show-account-footer="false"
      @new="newConversation"
      @switch="selectSession"
      @delete="deleteSession"
      @toggle-collapse="sidebarCollapsed = !sidebarCollapsed"
      @create-project="openCreateProject"
      @new-project-chat="newProjectChat"
      @toggle-project="toggleProject"
      @edit-project="openEditProject"
      @delete-project="removeProject"
    />

    <!-- 右侧对话区 -->
    <div class="chat-main">
      <!-- 与 Desktop 一致的简洁会话标题；追踪是管理端独有能力。 -->
      <header class="chat__conversation-header">
        <button
          v-if="sidebarCollapsed"
          type="button"
          class="chat__sidebar-expand"
          title="展开侧栏 (⌘B)"
          aria-label="展开侧栏"
          @click="sidebarCollapsed = false"
        >
          <svg viewBox="0 0 24 24" fill="none" aria-hidden="true">
            <rect x="3" y="3" width="18" height="18" rx="2.5" stroke="currentColor" stroke-width="1.7"/>
            <path d="M9 3v18M13.5 9.2 16.3 12l-2.8 2.8" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"/>
          </svg>
        </button>
        <strong class="chat__session-title" :title="activeSessionTitle">{{ activeSessionTitle }}</strong>
        <button
          v-if="sessionPersisted"
          type="button"
          class="chat__trace-button"
          title="查看调用链路（管理端）"
          aria-label="查看调用链路"
          @click="traceVisible = true"
        >
          <svg viewBox="0 0 24 24" fill="none" aria-hidden="true">
            <circle cx="6" cy="12" r="2" stroke="currentColor" stroke-width="1.7"/>
            <circle cx="18" cy="6" r="2" stroke="currentColor" stroke-width="1.7"/>
            <circle cx="18" cy="18" r="2" stroke="currentColor" stroke-width="1.7"/>
            <path d="m8 11 8-4M8 13l8 4" stroke="currentColor" stroke-width="1.7"/>
          </svg>
        </button>
      </header>

      <!-- 消息舞台:chat-body 自身滚动,右侧消息导航条挂在不滚动的舞台上才固定 -->
      <div class="chat-stage">
        <button
          v-if="turns.length > 0"
          type="button"
          class="chat__workspace-fab"
          :class="{ 'is-active': workspaceVisible }"
          title="会话工作区（文件列表与下载）"
          @click="workspace.toggleWorkspace()"
        >
          <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
            <path d="M22 19a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h5l2 3h9a2 2 0 0 1 2 2z"/>
          </svg>
          <span class="chat__workspace-fab-label">工作区</span>
        </button>
        <!-- 应用预览悬浮按钮:会话/项目绑定了应用时出现 -->
        <button
          v-if="boundApp"
          type="button"
          class="chat__workspace-fab chat__app-fab"
          :class="{ 'is-active': appPanelOpen }"
          title="应用预览"
          @click="appPanelOpen = !appPanelOpen"
        >
          <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
            <rect x="3" y="4" width="18" height="13" rx="2"/>
            <path d="M3 8.5h18M8 20h8M12 17v3"/>
          </svg>
          <span class="chat__workspace-fab-label">应用</span>
        </button>
        <!-- 消息区（含空状态欢迎页插槽与回到最新按钮） -->
        <ChatBody
          ref="bodyRef"
          :turns="turns"
          :assistant-emoji="assistantEmoji"
          :streaming="streaming"
          :agent-id="agentId"
          :current-session-id="conversationId"
          :kb-ids="sessionKbIds"
          :has-more="timelineHasMore"
          :loading-more="timelineLoadingMore"
          :loading="timelineLoading"
          @regenerate="regenerate"
          @load-older="onLoadOlder"
          @active-change="onActiveTurnChange"
        >
          <template #empty>
            <ChatWelcome
              :current-agent="null"
              :agent-color="agentColor"
              :user="currentUser"
              @use-prompt="usePrompt"
            >
              <template #input>
                <MessageInput
                  ref="inputRef"
                  :streaming="streaming"
                  :can-send="canSend"
                  :models="modelOptions"
                  :model-id="modelId"
                  :skills="skillOptions"
                  :skill-ids="skillIds"
                  :agents="agents"
                  :agent-id="agentId"
                  :context-usage="contextUsage"
                  :session-id="conversationId"
                  :connection-state="connectionState"
                  :show-meter="false"
                  context-meter-detail-mode="full"
                  :kbs="kbOptions"
                  :initial-kb-ids="sessionKbIds"
                  :kb-loading="kbLoading"
                  @send="sendMessage"
                  @stop="stopStream"
                  @change-model="modelId = $event"
                  @change-skills="skillIds = $event"
                  @change-agent="onAgentChange"
                  @change-kbs="onKbsChange"
                  @upload="uploadAttachment"
                  @manage-kb="openAdminPage('/ai/cap/kb')"
                />
              </template>
            </ChatWelcome>
          </template>
        </ChatBody>

        <!-- 右侧消息导航条:每条用户消息一个圆点,滚动定位 + 点击跳转 -->
        <ChatTimeline
          :user-messages="userMessages"
          :active-message-id="activeTimelineId"
          @jump="onTimelineJump"
        />
      </div>

      <!-- 输入区 -->
      <MessageInput
        v-if="turns.length > 0"
        ref="inputRef"
        :streaming="streaming"
        :can-send="canSend"
        :models="modelOptions"
        :model-id="modelId"
        :skills="skillOptions"
        :skill-ids="skillIds"
        :agents="agents"
        :agent-id="agentId"
        :context-usage="contextUsage"
        :session-id="conversationId"
        :connection-state="connectionState"
        :show-meter="true"
        context-meter-detail-mode="full"
        :kbs="kbOptions"
        :initial-kb-ids="sessionKbIds"
        :kb-loading="kbLoading"
        @send="sendMessage"
        @stop="stopStream"
        @change-model="modelId = $event"
        @change-skills="skillIds = $event"
        @change-agent="onAgentChange"
        @change-kbs="onKbsChange"
        @upload="uploadAttachment"
        @manage-kb="openAdminPage('/ai/cap/kb')"
      />
    </div>

    <WorkspaceDrawer
      ref="workspaceRef"
      :visible="workspaceVisible"
      :session-id="conversationId"
      :session-persisted="sessionPersisted"
      :project-id="activeProjectId"
      @close="workspaceVisible = false"
    />

    <AppPreviewPanel
      ref="appPanelRef"
      :visible="appPanelOpen"
      :app="boundApp"
      :session-id="conversationId"
      @close="appPanelOpen = false"
    />

    <ProjectDialog
      :visible="projectDialogVisible"
      :project="editingProject"
      @close="projectDialogVisible = false"
      @save="saveProject"
    />

    <TracePanel
      v-if="traceVisible"
      :session-id="currentSessionId"
      :loading="traceLoading"
      :overview="traceOverview"
      :current-run="traceCurrentRun"
      :spans="traceSpans"
      @open-run="openRunTrace"
      @back="traceCurrentRun = null; traceSpans = []"
      @close="traceVisible = false"
    />

  </div>
</template>

<script setup name="AiChat">
/**
 * AI 对话页 —— 编排层。
 *
 * <p>本文件只做三件事：
 * 1. 组装各 composable(useChatRun / useSessions / useAgent / useWorkspace / useChatMeta)；
 * 2. 定义它们之间的协作回调(sendMessage / uploadAttachment / regenerate)；
 * 3. 向模板暴露绑定名。
 * 模板由 ChatHeader / ChatBody(+ChatWelcome 插槽) / MessageInput / SessionSidebar 拼装，
 * 每个区块的具体实现都在对应组件里。
 */
import { ref, computed, watch, getCurrentInstance, onMounted, provide } from 'vue'
import { rollbackLastTurn } from '@/api/ai/chat'
import { getSessionUserMessages, saveSessionKbs, getSessionTraces, getRunTrace, listSession } from '@/api/ai/session'
import { listKbWorkbench } from '@/api/ai/kb'
import { listModelOptions } from '@/api/ai/model'
import { listSkillOptions } from '@/api/ai/skill'
import { uploadWorkspaceFile } from '@/api/ai/workspace'
import { createProject, deleteProject, getProject, listProject, updateProject } from '@/api/ai/project'
import { getAppBySession } from '@/api/ai/app'
import AppPreviewPanel from './components/AppPreviewPanel.vue'
import { useChatRun } from './composables/useChatRun'
import { useSessions } from './composables/useSessions'
import { useAgent } from './composables/useAgent'
import { useWorkspace } from './composables/useWorkspace'
import { useChatMeta } from './composables/useChatMeta'
import { setUiSkillOptions } from '@/lib/uiKit'
import useUserStore from '@/store/modules/user'
import {
  ChatBody, ChatTimeline, ChatWelcome, MessageInput, ProjectDialog,
  SessionSidebar, TracePanel, WorkspaceDrawer
} from '@agenthub-cloud/ui'



const { proxy } = getCurrentInstance()
const currentUser = useUserStore()
const inputRef = ref(null)
/** ChatBody 组件实例：发送/切会话时强制回底 */
const bodyRef = ref(null)

/**
 * 侧栏折叠 = 专注模式。本地记忆，刷新不丢；折叠后沿用 Desktop 的窄栏形态。
 */
const sidebarCollapsed = ref(localStorage.getItem('ai.chat.sidebarCollapsed') === '1')
watch(sidebarCollapsed, (v) => {
  localStorage.setItem('ai.chat.sidebarCollapsed', v ? '1' : '0')
})

/** Desktop 与 PC 共用的项目侧栏状态；PC 只负责把动作接到管理端 REST。 */
const projects = ref([])
const projectSessions = ref({})
const expandedProjectIds = ref([])
const pendingProjectId = ref(null)
const projectDialogVisible = ref(false)
const editingProject = ref(null)
const projectDetailLoading = ref(false)

// 会话/项目绑定的应用:绑定存在时右侧出现预览面板(应用由搭建智能体在对话里创建,见 docs/应用模块.md)
const boundApp = ref(null)
const appPanelOpen = ref(false)
const appPanelRef = ref(null)
const autoOpenedAppKey = ref('')

// ---------------------------------------------------------------------------
// 持久化运行 composable：WebSocket 只负责订阅，页面断开不会终止 Agent。
// 回调里引用的 sessionApi/workspace/meta/agent 在本函数之后才初始化，但事件都来自
// 异步通道(WebSocket / HTTP)，不会在 setup 同步阶段触发，闭包取值时已就绪。
// ---------------------------------------------------------------------------
const run = useChatRun({
  onDone: (doneEv) => {
    sessionApi.loadSessions({ silent: true })
    refreshProjectCollections()
    workspace.scheduleWorkspaceRefresh()
    // 本轮的 USER 行是执行器跑起来之后才落库的,发送那一刻拉音轨必然拉不到它。
    // 收尾时补一次:音轨补上这一条,顺带把 messageId 回填给页面上的这一轮。
    refreshUserMessages()
    // done 事件带 context 时直接更新刻度条
    if (doneEv && doneEv.context) {
      meta.contextUsage.value = {
        ...(meta.contextUsage.value || {}),
        ...doneEv.context
      }
    } else if (currentSessionId.value) {
      meta.loadContextUsage(currentSessionId.value, agent.agentId.value)
    }
    // 智能体可能在本轮创建了应用或重新构建了产物:刷新绑定并重载预览
    void refreshBoundApp()
    if (appPanelOpen.value) appPanelRef.value?.reload()
  },
  onError: (err) => { proxy.$modal.msgError(err.message || '对话失败') },
  onEvent: (ev) => {
    if (ev.type === 'ui' && ev.name === 'workspace.changes') {
      workspace.notifyWorkspaceChanges(ev.payload)
    }
    if (ev.type === 'tool_end' && workspace.isWriteTool(ev.name)) workspace.scheduleWorkspaceRefresh()
  },
  // 别的标签页在同一会话里结束了一轮：以消息事实表为准重建，不猜流式内容。
  onRemoteTurn: (sessionId) => { sessionApi.reloadTimeline(sessionId) }
})

const workspace = useWorkspace()
provide('openWorkspaceFile', (path) => workspace.openWorkspace(path))
const agent = useAgent({
  getStreaming: () => run.status.value === 'streaming',
  getHasTurns: () => run.turns.value.length > 0,
  // 确认切智能体后重置会话：闭包在回调触发时才求值，此时 sessionApi 已初始化。
  onStartNewConversation: () => {
    pendingProjectId.value = null
    sessionApi.newConversation()
  }
})
const meta = useChatMeta({
  connectionState: run.connectionState
})
const sessionApi = useSessions({
  run,
  agent,
  // ChatBody 通过组件 ref 暴露滚动能力；useSessions 不关心容器细节，只拿回调。
  scrollToBottom: (force) => bodyRef.value?.scrollToBottom(force),
  meta,
  getTurnCount: () => run.turns.value.length
})

const streaming = computed(() => run.status.value === 'streaming')

// 模板绑定：解构出的 ref 直接可用（workspaceRef 由子组件回填）
const {
  turns, connectionState, abort
} = run
const {
  sessions, currentSessionId, conversationId,
  sessionPersisted, sessionKbIds, sessionLoading,
  loadSessions, switchSession: switchSessionBase, newConversation: newConversationBase,
  deleteSession: delSession, markSessionCreated, markSessionPersisted,
  loadOlderMessages, timelineHasMore, timelineLoadingMore, timelineLoading
} = sessionApi

const rootSessions = computed(() => sessions.value.filter(session => session.projectId == null))
const activeSession = computed(() =>
  sessions.value.find(session => String(session.sessionId) === String(conversationId.value)) || null
)
const activeProjectId = computed(() => pendingProjectId.value || activeSession.value?.projectId || null)
const activeSessionTitle = computed(() =>
  activeSession.value?.title?.trim() || (sessionPersisted.value ? '未命名会话' : '新建对话')
)

/**
 * 拉取当前会话(或其项目)绑定的应用。
 * - 新会话未落库 / 未绑定 → 隐藏面板;
 * - 首次发现绑定(多为智能体在对话里刚建完应用)→ 自动展开预览;
 * - 每轮结束(onDone)复跑:工具新建应用或重新构建后都会刷新。
 */
async function refreshBoundApp() {
  const sessionId = conversationId.value
  if (!sessionId) {
    boundApp.value = null
    appPanelOpen.value = false
    autoOpenedAppKey.value = ''
    return
  }
  try {
    // 新会话未落库时接口返回 null,不需要前端预判"会话是否存在"
    const res = await getAppBySession(sessionId)
    const app = res?.data || null
    boundApp.value = app
    if (!app) {
      appPanelOpen.value = false
      autoOpenedAppKey.value = ''
      return
    }
    const key = sessionId + ':' + app.appId
    if (autoOpenedAppKey.value !== key) {
      autoOpenedAppKey.value = key
      appPanelOpen.value = true
    }
  } catch {
    // 拉不到就当没有绑定,不打扰对话
    boundApp.value = null
  }
}

watch(conversationId, () => { void refreshBoundApp() })

/* ---- TracePanel 数据接线(取数逻辑移植自旧 EP 版 TracePanel,组件只渲染) ---- */
const traceVisible = ref(false)
const traceLoading = ref(false)
const traceOverview = ref([])
const traceCurrentRun = ref(null)
const traceSpans = ref([])
// 旧行为恢复:打开面板才拉取(切会话自动拉取会打未落库会话,产生 404 噪音)
watch(traceVisible, (visible) => {
  if (visible && currentSessionId.value) {
    traceCurrentRun.value = null
    traceSpans.value = []
    loadTraceOverview()
  }
})
async function loadTraceOverview() {
  if (!currentSessionId.value) return
  traceLoading.value = true
  try {
    const res = await getSessionTraces(currentSessionId.value)
    traceOverview.value = (res.data && Array.isArray(res.data) ? res.data : []) || []
  } finally {
    traceLoading.value = false
  }
}
async function openRunTrace(runId) {
  traceLoading.value = true
  try {
    const res = await getRunTrace(currentSessionId.value, runId)
    const data = res.data || {}
    traceSpans.value = data.spans || []
    traceCurrentRun.value = traceOverview.value.find(r => r.runId === runId) || { runId }
  } finally {
    traceLoading.value = false
  }
}
const {
  agents, agentId, agentColor, assistantEmoji, canSend,
  changeAgent: onAgentChange
} = agent
const {
  workspaceVisible, workspaceRef
} = workspace
const {
  contextUsage
} = meta

/** 链路追踪面板(会话轮次概览 + 单轮瀑布图) */

/** 会话知识库可选项(服务端已只返回当前用户可访问);一次加载,供输入区下拉复用 */
const kbOptions = ref([])
const kbOptionsLoaded = ref(false)
const kbLoading = ref(false)

/** 输入区的本轮模型与技能。组件库把二者做成受控选择器，宿主必须持有状态。 */
const modelOptions = ref([])
const modelId = ref(null)
const skillOptions = ref([])
const skillIds = ref([])

async function loadRuntimeOptions() {
  const [models, skills] = await Promise.allSettled([listModelOptions(), listSkillOptions()])
  modelOptions.value = models.status === 'fulfilled' ? (models.value.data || []) : []
  skillOptions.value = skills.status === 'fulfilled' ? (skills.value.data || []) : []
  setUiSkillOptions(skillOptions.value)
}

function openAdminPage(path) {
  proxy.$router.push(path)
}

function newConversation(projectId = null) {
  pendingProjectId.value = projectId == null ? null : Number(projectId)
  newConversationBase()
}

function selectSession(sessionId) {
  pendingProjectId.value = null
  return switchSessionBase(sessionId)
}

async function loadProjects() {
  try {
    const res = await listProject({ pageNum: 1, pageSize: 100 })
    projects.value = res.rows || []
    const available = new Set(projects.value.map(project => String(project.projectId)))
    projectSessions.value = Object.fromEntries(
      Object.entries(projectSessions.value).filter(([projectId]) => available.has(String(projectId)))
    )
    expandedProjectIds.value = expandedProjectIds.value.filter(projectId => available.has(String(projectId)))
  } catch (_) {
    projects.value = []
  }
}

async function loadProjectSessions(projectId) {
  try {
    const res = await listSession({ pageNum: 1, pageSize: 100, projectId })
    projectSessions.value = { ...projectSessions.value, [projectId]: res.rows || [] }
  } catch (e) {
    proxy.$modal.msgError(e.message || '加载项目会话失败')
  }
}

async function refreshProjectCollections() {
  const projectId = activeProjectId.value
  await loadProjects()
  if (projectId != null && expandedProjectIds.value.includes(Number(projectId))) {
    await loadProjectSessions(Number(projectId))
  }
}

async function toggleProject(projectId) {
  const id = Number(projectId)
  if (expandedProjectIds.value.includes(id)) {
    expandedProjectIds.value = expandedProjectIds.value.filter(item => item !== id)
    return
  }
  expandedProjectIds.value = [...expandedProjectIds.value, id]
  await loadProjectSessions(id)
}

async function newProjectChat(projectId) {
  const id = Number(projectId)
  if (!expandedProjectIds.value.includes(id)) {
    expandedProjectIds.value = [...expandedProjectIds.value, id]
  }
  await loadProjectSessions(id)
  newConversation(id)
}

function openCreateProject() {
  editingProject.value = null
  projectDialogVisible.value = true
}

async function openEditProject(project) {
  if (!project?.projectId || projectDetailLoading.value) return
  projectDetailLoading.value = true
  try {
    const res = await getProject(project.projectId)
    editingProject.value = res.data || res
    projectDialogVisible.value = true
  } catch (e) {
    proxy.$modal.msgError(e.message || '项目详情加载失败')
  } finally {
    projectDetailLoading.value = false
  }
}

async function saveProject(data) {
  try {
    if (data.projectId) await updateProject(data.projectId, data)
    else await createProject(data)
    await loadProjects()
    projectDialogVisible.value = false
  } catch (e) {
    proxy.$modal.msgError(e.message || '保存项目失败')
  }
}

function removeProject(project) {
  if (!project?.projectId) return
  proxy.$modal.confirm(`确认删除项目「${project.projectName}」？该项目下的所有会话也会删除。`).then(async () => {
    await deleteProject(project.projectId)
    expandedProjectIds.value = expandedProjectIds.value.filter(id => Number(id) !== Number(project.projectId))
    if (Number(activeProjectId.value) === Number(project.projectId)) newConversation()
    await Promise.all([loadProjects(), loadSessions({ silent: true })])
    proxy.$modal.msgSuccess('已删除')
  }).catch(() => {})
}

async function deleteSession(sessionId) {
  const session = sessions.value.find(item => String(item.sessionId) === String(sessionId))
  const deleted = await delSession(sessionId)
  if (!deleted) return
  if (session?.projectId != null) await loadProjectSessions(Number(session.projectId))
  await loadProjects()
}

/** 右侧消息导航:当前视口所在的用户消息轮次 id */
const activeTimelineId = ref(null)
/** 全部用户消息(音轨全量数据,不受聊天区分页影响) */
const userMessages = ref([])

function onActiveTurnChange(id) {
  activeTimelineId.value = id
}

/**
 * 拉取会话内全部用户消息(音轨数据源)。
 *
 * <p>依赖 sessionPersisted 而不是只看 currentSessionId:新会话在首轮发送前,
 * currentSessionId 已经被占位 id 顶上了,但后端还没有这一行 —— 那时候请求必然
 * 拿到「会话不存在」,全局拦截器还会弹一个红条。等落库确认后再拉,
 * 顺带让新会话首轮发完就有音轨,不必切走再切回。
 */
async function refreshUserMessages() {
  const sid = currentSessionId.value
  if (!sid || !sessionPersisted.value) {
    userMessages.value = []
    return
  }
  try {
    const res = await getSessionUserMessages(sid)
    userMessages.value = (res.data && Array.isArray(res.data) ? res.data : []) || []
    backfillTurnMessageIds()
  } catch (_) {
    // 拉取失败不影响聊天,音轨退化为空
    userMessages.value = []
  }
}

watch([currentSessionId, sessionPersisted], refreshUserMessages)

/**
 * 把音轨里的真实 messageId 回填到本页实时产生的轮次上。
 *
 * <p>本页发出去的一轮,turn.userMsg 是 newTurn() 造的内存对象,只有 content,
 * 没有 messageId —— messageId 要等 ChatTurnRunner 落库才有,而流式收尾
 * (finishTurn)并不会把它带回来。结果是这一轮的 DOM 上没有 data-message-id:
 * 点音轨最新那条永远匹配不上、于是一路往前翻页,最后弹「目标消息在更早的
 * 历史中,未能定位」;滚动高亮也会漏掉这些轮次。
 *
 * <p>对齐键用 runId(音轨接口一并返回),不用内容或顺序:同一句话重复发、
 * 分页只加载了部分历史,这两种情况下顺序/内容对齐都会错位。
 */
function backfillTurnMessageIds() {
  const byRunId = new Map()
  for (const m of userMessages.value) {
    if (m.runId && m.messageId != null) byRunId.set(String(m.runId), m)
  }
  if (!byRunId.size) return
  for (const t of turns.value) {
    if (!t.userMsg || t.userMsg.messageId != null || !t.runId) continue
    const hit = byRunId.get(String(t.runId))
    if (!hit) continue
    t.userMsg.messageId = hit.messageId
    if (!t.userMsg.createTime) t.userMsg.createTime = hit.createTime
  }
}

/**
 * 点击音轨跳转:目标已在当前分页里 → 直接跳;
 * 否则往前翻页(复用时间线分页)直到加载到该轮,再跳。
 */
async function onTimelineJump(id) {
  if (jumpToLoaded(id)) return
  proxy.$modal.loading('正在定位历史消息…')
  try {
    // 先补一次回填:目标多半是本页刚聊出来的那几轮,它们已经在屏幕上,
    // 只是还没拿到 messageId —— 往前翻页找它是南辕北辙。
    await refreshUserMessages()
    if (jumpToLoaded(id)) return
    // 目标不在「更早」的方向上,翻页翻不出来,别白翻 40 页
    if (!worthPagingBack(id)) {
      proxy.$modal.msgWarning('暂时定位不到这条消息,稍后再试')
      return
    }
    let guard = 0
    while (guard++ < 40 && timelineHasMore.value) {
      await loadOlderMessages()
      if (jumpToLoaded(id)) return
    }
    proxy.$modal.msgWarning('目标消息在更早的历史中,未能定位')
  } finally {
    proxy.$modal.closeLoading()
  }
}

/** 目标已在当前 turns 里就滚过去,返回是否命中 */
function jumpToLoaded(id) {
  const hit = turns.value.some(t => t.userMsg && String(t.userMsg.messageId) === String(id))
  if (hit) bodyRef.value?.scrollToMessage(id)
  return hit
}

/**
 * 往前翻页找这条消息值不值得。
 *
 * <p>只有目标确实比已加载的最早一轮更早才值得。另外没有任何一轮带 messageId 时
 * 也是白翻 —— loadOlderMessages 的游标就取自「第一个带 messageId 的轮次」,
 * 找不到锚点它直接 return,循环会空转到 40 次上限。
 */
function worthPagingBack(id) {
  const loaded = turns.value
    .map(t => t.userMsg && t.userMsg.messageId)
    .filter(v => v != null)
    .map(Number)
  if (!loaded.length) return false
  return Number(id) < Math.min(...loaded)
}

function usePrompt(p) {
  inputRef.value?.setText(p)
}

/** 加载更早消息:先记录滚动位置,加载完成后补偿,视口不跳 */
function onLoadOlder() {
  bodyRef.value?.preparePrepend?.()
  loadOlderMessages().finally(() => {
    bodyRef.value?.prependAdjustment?.()
  })
}

async function sendMessage(data, rawAttachments) {
  if (!agentId.value) {
    proxy.$modal.msgWarning('请先选择智能体')
    return
  }
  // @agenthub-cloud/ui >= 0.1.2 的 MessageInput 发送一个结构化对象
  // { content, attachments, kbIds }；旧的本地组件则发送 (text, attachments)。
  // 这里同时兼容两种形状，避免把整个对象塞进后端的 String message 字段，
  // 否则 Spring 会在进入控制器前直接报 START_OBJECT 反序列化失败。
  const text = typeof data === 'string' ? data : (data?.content || '')
  const attachments = Array.isArray(data?.attachments) ? data.attachments : (rawAttachments || [])
  const kbIds = Array.isArray(data?.kbIds) ? data.kbIds : sessionKbIds.value
  const selectedSkillIds = Array.isArray(data?.skillIds) ? data.skillIds : skillIds.value
  const payload = {
    sessionId: conversationId.value,
    agentId: agentId.value,
    message: text,
    modelId: modelId.value,
    skillIds: selectedSkillIds
  }
  const createdProjectId = pendingProjectId.value
  if (createdProjectId != null) payload.projectId = createdProjectId
  if (attachments && attachments.length) payload.attachments = attachments
  // 会话级知识库选择：始终携带(空数组=清空)。首轮后端 create() 里随会话落库，
  // 老会话则是整组替换(服务端 requireKb 校验后删旧插新)。
  payload.kbIds = kbIds
  // 新会话首轮发送后由后端建行，这里先占上 currentSessionId，让它出现在列表里、刻度条能刷新
  markSessionCreated()
  // 用户主动发消息 = 明确想看最新，强制回到底部并恢复跟随
  bodyRef.value?.scrollToBottom(true)
  const result = await run.send(text, payload)
  if (!result) return
  // 技能是本轮语义；成功创建运行后清空，失败则保留给用户直接重试。
  skillIds.value = []
  // 后端创建运行时已经持久化会话 —— 这是「会话确实存在」的确认点。
  // 新会话:sessionPersisted 由 false 翻真，watch 会拉一次音轨，这里不能再拉(否则重复请求)。
  // 老会话:标志本来就是真、不产生变化，watch 不触发，得显式刷新一次。
  // 注意这一拉未必带得回本轮 —— USER 行由执行器异步落库，跟这里是竞态;
  // 本轮进音轨的确定时点是 onDone 里那次刷新。
  const wasPersisted = sessionPersisted.value
  markSessionPersisted()
  pendingProjectId.value = null
  if (wasPersisted) refreshUserMessages()
  // 新会话要立刻补进侧栏，切走后才找得回。
  // 已在列表里的老会话不必这时候拉 —— 本轮结束时那次刷新会带上新的标题和 token 数。
  // 注意 sessions 是 ref，必须 .value 取数组：直接 sessions.some(...) 会抛 TypeError，
  // 新会话反而永远补不进侧栏。
  if (!sessions.value.some(s => s.sessionId === currentSessionId.value)) {
    loadSessions({ silent: true })
  }
  loadProjects()
  if (createdProjectId != null) loadProjectSessions(createdProjectId)
}

/**
 * 上传附件。文件先落到会话工作区，成功后把服务端返回的路径回填到 MessageInput 的
 * 待发送列表上 —— 真正告知模型是在发送那一刻，随消息的 attachments 一起过去。
 */
function uploadAttachment(file, item) {
  const projectId = activeProjectId.value
  uploadWorkspaceFile(conversationId.value, file, null, projectId)
    .then((res) => {
      const d = res.data || {}
      item.path = d.path
      item.name = d.name || item.name
      item.mime = d.mime || item.mime
      item.size = d.size != null ? d.size : item.size
      item.uploading = false
      // 上传会顺带把会话行建出来（后端 requireOrCreateSession）。
      // 这里同步本地状态，否则侧边栏看不到这个会话，用户会以为文件传丢了。
      if (!currentSessionId.value) {
        markSessionCreated()
        loadSessions({ silent: true })
      }
      // 上传成功 = 后端这一行已经存在，无论会话是新是旧。
      markSessionPersisted()
      pendingProjectId.value = null
      if (projectId != null) loadProjectSessions(Number(projectId))
      else loadSessions({ silent: true })
      // 传完文件工作区就变了，面板开着的话刷一下
      workspace.scheduleWorkspaceRefresh()
    })
    .catch((e) => {
      item.uploading = false
      proxy.$modal.msgError('「' + item.name + '」上传失败：' + (e.message || '请重试'))
      // 失败的条目留在列表里会误导用户以为传成功了，摘掉它
      inputRef.value?.dropPending(item)
    })
}

/** 重新生成：回滚最后一轮消息后用原文重发 */
async function regenerate(turn) {
  const text = turn?.userMsg?.content
  if (!text || streaming.value) return
  try {
    await rollbackLastTurn(currentSessionId.value, agentId.value)
  } catch (e) {
    proxy.$modal.msgError('回滚失败，请重试')
    return
  }
  // 回滚成功后移除本地这一轮，再用原文重发
  turns.value.splice(turns.value.length - 1, 1)
  await sendMessage({ content: text, skillIds: turn?.skillIds || [] })
}

function stopStream() {
  abort()
}

/**
 * 加载当前用户可访问的知识库列表。
 *
 * <p>必须和“知识库”页面共用 workbench 接口：该接口会在 SQL 预筛后再按
 * {@code KbAccessPolicy} 校验，不能使用历史 /list 接口，否则会出现下拉可选、
 * 实际检索无权使用的假可见项。
 */
async function loadKbOptions() {
  if (kbOptionsLoaded.value || kbLoading.value) return
  kbLoading.value = true
  try {
    const res = await listKbWorkbench({ pageNum: 1, pageSize: 100 })
    kbOptions.value = (res.data?.rows || []).filter(k => k && k.kbId != null)
    kbOptionsLoaded.value = true
  } catch (_) {
    // 加载失败不影响聊天,下拉退化为空;下次打开时重试
  } finally {
    kbLoading.value = false
  }
}

/**
 * 输入区知识库多选变化(勾选/取消即时生效)。
 *
 * <p>已落库的会话直接调后端 PUT 整组替换;新会话(首轮前)后端还没有这一行,
 * 只更新本地 state —— 首条消息随 payload 一起由 create() 落库,两端保持同一份。
 * 失败(流中 requireNoActiveRun 拦截 / 网络)回滚勾选并提示。
 */
async function onKbsChange(ids) {
  const prev = sessionKbIds.value
  sessionKbIds.value = ids
  if (!conversationId.value || !(sessionPersisted.value && currentSessionId.value)) return
  try {
    await saveSessionKbs(currentSessionId.value, ids)
  } catch (e) {
    sessionKbIds.value = prev
    proxy.$modal.msgError('保存知识库失败：' + (e.message || '请重试'))
  }
}

onMounted(() => {
  agent.loadAgents()
  sessionApi.loadSessions()
  loadProjects()
  loadKbOptions()
  loadRuntimeOptions()
  // 会话监听不等 loadSessions：即使停在一个还没落库的新对话上，
  // 别处一旦在同一 sessionId 上开跑，这里也要立刻跟上。
  run.watchSession(conversationId.value)
})
</script>

<style scoped lang="scss">
@use '../../../assets/styles/ai-tokens.scss' as *;

.chat-page {
  font-family: $font;
  display: flex;
  flex-direction: row;
  height: calc(100vh - 50px);
  padding: 0;
  gap: 0;
  overflow: hidden;
  background: var(--ai-page-base);
  -webkit-font-smoothing: antialiased;
  @media (max-width: 768px) { :deep(.sidebar) { display: none; } }
}

.chat-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

.chat__conversation-header {
  height: 58px;
  flex: 0 0 58px;
  display: flex;
  align-items: center;
  gap: 24px;
  padding: 0 32px;
  border-bottom: 1px solid var(--divider);
  background: color-mix(in srgb, var(--bg) 92%, var(--bg-raised));
}

.chat__sidebar-expand,
.chat__trace-button {
  width: 30px;
  height: 30px;
  flex: 0 0 30px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border: 0;
  border-radius: 8px;
  background: transparent;
  color: var(--text-tertiary);
  cursor: pointer;
  transition: color 140ms ease, background 140ms ease, transform 140ms ease;

  svg { width: 18px; height: 18px; }
  &:hover,
  &:focus-visible {
    color: var(--text);
    background: var(--bg-hover);
    outline: none;
  }
  &:active { transform: scale(0.94); }
}

.chat__trace-button { margin-left: auto; }

.chat__session-title {
  max-width: min(560px, 60vw);
  overflow: hidden;
  color: var(--text);
  font-size: 16px;
  font-weight: 640;
  text-overflow: ellipsis;
  white-space: nowrap;
}

/* 消息舞台:包裹滚动消息区,自身不滚动 —— 右侧消息导航条 absolute 挂在这里才固定 */
.chat-stage {
  position: relative;
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
}

.chat__workspace-fab {
  position: absolute;
  right: 0;
  top: 50%;
  transform: translateY(-50%);
  z-index: 20;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 6px;
  width: 48px;
  padding: 14px 0;
  border-radius: 12px 0 0 12px;
  border: 1px solid var(--accent-border);
  border-right: none;
  background: var(--accent);
  color: #fff;
  cursor: pointer;
  box-shadow: -4px 0 20px rgba(37, 99, 235, 0.25), -2px 0 8px rgba(37, 99, 235, 0.15);
  transition: all 0.22s cubic-bezier(0.16, 1, 0.3, 1);

  &:hover {
    width: 54px;
    background: var(--accent-hover, #1d4ed8);
    box-shadow: -6px 0 28px rgba(37, 99, 235, 0.35), -2px 0 12px rgba(37, 99, 235, 0.2);
  }
  &.is-active {
    background: var(--bg-elevated);
    color: var(--accent);
    border-color: var(--accent-border);
    box-shadow: -4px 0 16px var(--accent-weak), -2px 0 6px var(--accent-weak);
  }
}

.chat__workspace-fab-label {
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.5px;
  writing-mode: vertical-rl;
  text-orientation: mixed;
  line-height: 1;
}

/* 应用预览按钮:叠在工作区按钮上方 */
.chat__app-fab {
  top: calc(50% - 96px);
  transform: none;
}
</style>
