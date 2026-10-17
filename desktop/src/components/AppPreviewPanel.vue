<script setup>
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { openApp, getAppPublish, publishApp, unpublishApp } from '../api/app'
import { toast, confirmDanger } from '@agenthub-cloud/ui'
import AppAssistantPanel from './AppAssistantPanel.vue'
import { bindAppPageCaller, unbindAppPageCaller } from '../lib/appPageBridge'

/**
 * 会话/项目绑定应用的预览面板。
 *
 * 两种用法:
 *   1. 会话里预览(`:app` 传应用实体,含 appId/appName)—— ChatView 用;
 *   2. **分享链接**（`:app-id` 只给 id）—— SharedAppView 用;应用名等 openApp 回来再填。
 * 两者共用同一份实现,免得 iframe 握手、页面桥、助手各写一套。
 *
 * 宿主职责:向 iframe 里的应用注入数据上下文 —— 应用发 `agenthub-app:hello`,
 * 本面板校验消息来源是当前 iframe 后回发 `agenthub-app:context`(令牌/apiBase/schema)。
 * 应用侧 SDK 见模板 src/data.ts;服务端契约见 docs/应用模块.md §4。
 */
const props = defineProps({
  visible: { type: Boolean, default: false },
  app: { type: Object, default: null },
  /** 只给 id 的模式(分享页):没有应用实体时用它 */
  appId: { type: [Number, String], default: null },
  sessionId: { type: String, default: '' }
})
const emit = defineEmits(['close', 'opened'])

const frameRef = ref(null)
const frameSrc = ref('')
const frameKey = ref(0)
const loading = ref(false)
const errorText = ref('')
const openResult = ref(null)

/** 实际要打开的应用 id:优先应用实体,其次外部传入的 appId */
const effectiveAppId = computed(() => {
  const fromEntity = props.app?.appId
  if (fromEntity != null) return fromEntity
  const raw = props.appId
  if (raw == null || raw === '') return null
  const n = Number(raw)
  return Number.isFinite(n) && n > 0 ? n : null
})

/** 应用名:实体 → openApp 返回 → 兜底「应用 #id」 */
const appName = computed(() =>
  props.app?.appName || openResult.value?.appName || (effectiveAppId.value ? '应用 #' + effectiveAppId.value : '应用'))

/** 调用者是否归属人。非归属人也能打开,但搭建侧动作(发布/撤销)不给他出现。 */
const isOwner = computed(() => openResult.value?.owner !== false)

/** 应用助手开关。切应用时重置,免得助手停顿在另一个应用的会话上。 */
const assistantOpen = ref(false)

/**
 * 应用内助手上下文:由 openApp 的 assistant 段下发(agentId/projectId/sessionType)。
 * null = 该应用没有助手(存量应用)或助手已停用 —— 此时入口按钮不出现。
 */
const assistantContext = computed(() => openResult.value?.assistant || null)

function apiBase() {
  return import.meta.env.VITE_APP_BASE_API || ''
}

async function loadPreview() {
  const appId = effectiveAppId.value
  if (!props.visible || !appId) return
  loading.value = true
  errorText.value = ''
  frameSrc.value = ''
  openResult.value = null
  // 换应用就收起助手:否则会停在上一个应用的会话上
  assistantOpen.value = false
  // 旧页面的在途请求立刻失败,并把桥摘掉(新 iframe 加载完会重新挂)
  failPendingCalls('应用已切换,页面请求已取消')
  unbindAppPageCaller()
  try {
    const res = await openApp(appId)
    openResult.value = res?.data || null
    if (!openResult.value?.entryPath) {
      errorText.value = '打开失败'
      return
    }
    frameSrc.value = apiBase() + openResult.value.entryPath + '?t=' + Date.now()
    frameKey.value += 1
    emit('opened', openResult.value)
  } catch (error) {
    errorText.value = error?.msg || '打开失败'
  } finally {
    loading.value = false
  }
}

/** 重新打开:换新票据并重载 iframe(代码改过后要先让智能体重跑 sh check.sh build) */
function reload() {
  void loadPreview()
}

function onFrameLoad() {
  loading.value = false
  // iframe 就绪:把页面桥接到助手工具上(工具 handler 拿不到组件实例,只能走这层)
  bindAppPageCaller(callFrame)
}

/* ==========================================================================
   页面桥:助手工具 → postMessage → 应用页面 → 回传
   协议见后端 ruoyi-system 的 ai/app-bridge.js;这里只做请求/应答配对。
   ========================================================================== */
const pendingCalls = new Map()
let callSeq = 0
/**
 * 页面工具各自的等待上限,对齐 baize 工具库的 timeoutMs(read 30s / operate 90s)。
 * 一次填十来个字段再提交是正常操作,统一压到 15s 会把多步操作误判成失败。
 */
const PAGE_TOOL_TIMEOUT_MS = {
  readCurrentApp: 30000,
  operateCurrentApp: 90000,
  captureCurrentApp: 60000,
  getAppMethods: 15000,
  callAppMethod: 60000
}

function callFrame(name, args) {
  const frame = frameRef.value
  if (!frame?.contentWindow) {
    return Promise.reject(new Error('应用页面还没准备好,请稍候再试'))
  }
  const callId = 'appcall-' + (++callSeq)
  const timeout = PAGE_TOOL_TIMEOUT_MS[name] || 30000
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => {
      pendingCalls.delete(callId)
      reject(new Error('应用页面没有响应:页面可能已跳转,或桥脚本没注入成功'))
    }, timeout)
    pendingCalls.set(callId, { resolve, reject, timer })
    frame.contentWindow.postMessage({
      type: 'agenthub-app:tool-request',
      callId,
      name,
      args: args || {}
    }, '*')
  })
}

/** 页面重载/关闭时让所有在途请求立刻失败,不留下挂着的 Promise。 */
function failPendingCalls(reason) {
  pendingCalls.forEach(pending => {
    clearTimeout(pending.timer)
    pending.reject(new Error(reason))
  })
  pendingCalls.clear()
}

/** 宿主握手:校验来源是当前 iframe,再注入应用数据上下文 */
function onMessage(event) {
  const frame = frameRef.value
  const result = openResult.value
  if (!frame || !result || event.source !== frame.contentWindow) return
  const payload = event.data || {}

  // 页面桥的应答:按 callId 唤醒对应的 Promise
  if (payload.type === 'agenthub-app:tool-result') {
    const pending = pendingCalls.get(payload.callId)
    if (!pending) return
    pendingCalls.delete(payload.callId)
    clearTimeout(pending.timer)
    if (payload.ok) {
      pending.resolve(payload.data)
    } else {
      pending.reject(new Error(payload.error || '应用页面执行失败'))
    }
    return
  }

  if (payload.type !== 'agenthub-app:hello') return
  frame.contentWindow.postMessage({
    type: 'agenthub-app:context',
    context: {
      appId: String(result.appId),
      apiBase: result.apiBase,
      appToken: result.appToken,
      profile: result.profile,
      expiresAt: result.expiresAt
    }
  }, '*')
}

watch(() => [props.visible, effectiveAppId.value], ([visible, appId]) => {
  if (visible) void loadPreview()
}, { immediate: true })

/* ==========================================================================
   发布:把构建产物(app/dist)发到公网域名,域名只填前缀,后缀由服务端配置下发
   ========================================================================== */
const publishOpen = ref(false)
const publishLoading = ref(false)
const publishing = ref(false)
const unpublishing = ref(false)
const publishRecord = ref(null)
const publishSuffix = ref('')
const publishDomain = ref('')

function openPublish() {
  const appId = effectiveAppId.value
  if (!appId) return
  publishOpen.value = true
  publishLoading.value = true
  publishRecord.value = props.app?.publish || null
  publishDomain.value = props.app?.publish?.subdomain || ''
  getAppPublish(appId).then(res => {
    publishRecord.value = res?.data || null
    if (res?.publishSuffix) publishSuffix.value = res.publishSuffix
    if (!publishDomain.value && publishRecord.value?.subdomain) {
      publishDomain.value = publishRecord.value.subdomain
    }
  }).catch(() => {}).finally(() => { publishLoading.value = false })
}

/**
 * 复制分享链接。
 *
 * <p>链接只带 appId —— 同平台**任何已登录用户**打开都能用这个应用,并且
 * 各自拥有自己的助手(运行项目按 (app, user) 唯一,历史/工作区互不可见)。
 * 没登录会被路由拦到登录页,登录后自动回到这个应用。
 */
async function shareApp() {
  const appId = effectiveAppId.value
  if (!appId) return
  const { origin } = globalThis.location
  const link = origin + globalThis.location.pathname + '#/app/' + appId
  try {
    if (navigator.clipboard?.writeText) {
      await navigator.clipboard.writeText(link)
    } else {
      // 非安全上下文(局域网 http)没有 clipboard API,退化成选中提示
      const el = document.createElement('textarea')
      el.value = link
      document.body.appendChild(el)
      el.select()
      document.execCommand('copy')
      document.body.removeChild(el)
    }
    toast('分享链接已复制:' + link)
  } catch (error) {
    toast('复制失败,请手动复制:' + link)
  }
}

function closePublish() {
  publishOpen.value = false
  publishRecord.value = null
  publishDomain.value = ''
}

async function doPublish() {
  const appId = effectiveAppId.value
  const domain = (publishDomain.value || '').trim()
  if (!appId) return
  if (!domain) {
    toast('请填写域名前缀(例如 my-notes)')
    return
  }
  publishing.value = true
  try {
    const res = await publishApp(appId, domain)
    publishRecord.value = res?.data || null
    toast('已发布:' + (publishRecord.value?.entryUrl || ''))
    if (publishRecord.value?.verifyStatus === 'FAILED') {
      toast(publishRecord.value.message || '已发布,但网关探测未通过')
    }
  } catch (error) {
    toast(error?.msg || '发布失败')
  } finally {
    publishing.value = false
  }
}

async function doUnpublish() {
  const appId = effectiveAppId.value
  if (!appId) return
  const ok = await confirmDanger('下线发布', '下线后该域名立即不可访问,且域名会释放给其他应用使用。确定下线?',
    { okLabel: '下线', cancelLabel: '取消' })
  if (!ok) return
  unpublishing.value = true
  try {
    const res = await unpublishApp(appId)
    toast('已下线:' + (res?.data?.domain || ''))
    publishRecord.value = null
    publishDomain.value = ''
  } catch (error) {
    toast(error?.msg || '下线失败')
  } finally {
    unpublishing.value = false
  }
}

function copyEntryUrl() {
  const url = publishRecord.value?.entryUrl
  if (!url) return
  navigator.clipboard?.writeText(url).then(() => toast('已复制:' + url)).catch(() => toast('复制失败,请手动复制'))
}

onMounted(() => window.addEventListener('message', onMessage))
onBeforeUnmount(() => {
  window.removeEventListener('message', onMessage)
  // 面板销毁:摘掉页面桥并让在途请求失败,避免助手工具挂在一个已经没了的页面
  failPendingCalls('应用预览已关闭')
  unbindAppPageCaller()
})

defineExpose({ reload })
</script>

<template>
  <aside v-if="visible && effectiveAppId" class="app-preview" aria-label="应用预览">
    <header class="app-preview__header">
      <div class="app-preview__title">
        <span class="app-preview__dot"></span>
        <strong :title="appName">{{ appName }}</strong>
        <span class="app-preview__badge">预览</span>
      </div>
      <div class="app-preview__actions">
        <!-- 助手入口:只有该应用确实配了助手时才出现(存量应用没有,不占位) -->
        <button
          v-if="assistantContext"
          type="button"
          class="app-preview__btn"
          :class="{ 'is-active': assistantOpen }"
          title="应用助手:在这个应用里查数据、办业务"
          @click="assistantOpen = !assistantOpen"
        >助手</button>
        <button type="button" class="app-preview__btn" title="复制分享链接:同平台已登录的人打开即可使用,并各自拥有自己的助手" @click="shareApp">分享</button>
        <button v-if="isOwner" type="button" class="app-preview__btn" title="发布到公网域名" @click="openPublish">发布</button>
        <button type="button" class="app-preview__btn" title="重新加载预览(代码改过后需先重新构建)" @click="reload">刷新</button>
        <button type="button" class="app-preview__btn" title="收起预览" @click="emit('close')">收起</button>
      </div>
    </header>
    <div class="app-preview__body">
      <div v-if="errorText" class="app-preview__error">{{ errorText }}</div>
      <iframe
        v-else-if="frameSrc"
        ref="frameRef"
        :key="frameKey"
        :src="frameSrc"
        class="app-preview__frame"
        sandbox="allow-scripts allow-forms allow-popups allow-downloads"
        referrerpolicy="no-referrer"
        @load="onFrameLoad"
      ></iframe>
      <div v-else class="app-preview__loading">正在准备预览…</div>

      <!-- 助手浮窗:压在应用下方,不与 iframe 抢高度(应用要能一直看得见) -->
      <div v-if="assistantOpen && assistantContext" class="app-preview__assistant">
        <AppAssistantPanel
          :assistant="assistantContext"
          :visible="assistantOpen"
          @close="assistantOpen = false"
        />
      </div>
    </div>

    <!-- 发布弹层:留在预览面板内(桌面端没有全局弹窗容器,操作与预览同屏更好对照) -->
    <div v-if="publishOpen" class="publish" @click.self="closePublish">
      <section class="publish__card">
        <header class="publish__head">
          <strong>发布应用</strong>
          <button type="button" class="publish__close" @click="closePublish">✕</button>
        </header>
        <div class="publish__body">
          <p v-if="publishLoading" class="publish__tip">正在读取发布状态…</p>
          <label class="publish__label" for="publish-domain">域名前缀</label>
          <div class="publish__input">
            <input
              id="publish-domain"
              v-model="publishDomain"
              class="publish__field"
              placeholder="my-notes"
              maxlength="40"
              :disabled="publishing"
              @keyup.enter="doPublish"
            />
            <span class="publish__suffix">.{{ publishSuffix }}</span>
          </div>
          <p class="publish__tip">
            只能用英文小写字母、数字和连字符(不能用中文),长度 3~40。
            <template v-if="publishDomain">发布后访问 <b>https://{{ publishDomain }}.{{ publishSuffix }}/</b></template>
          </p>
          <p class="publish__tip publish__tip--dim">
            发布的是当前构建产物(app/dist):代码改过后先让智能体执行 <code>sh check.sh build</code>,再发布一次覆盖线上内容。
          </p>

          <div v-if="publishRecord" class="publish__record">
            <div class="publish__row">
              <span class="publish__url">{{ publishRecord.entryUrl }}</span>
              <button type="button" class="publish__mini" @click="copyEntryUrl">复制</button>
              <a class="publish__mini" :href="publishRecord.entryUrl" target="_blank" rel="noopener">打开</a>
            </div>
            <div class="publish__meta">
              版本 {{ publishRecord.appVersion || '—' }} · {{ publishRecord.fileCount || 0 }} 个文件
            </div>
            <div v-if="publishRecord.verifyStatus === 'OK'" class="publish__ok">网关探测正常,域名已可直接访问</div>
            <div v-else-if="publishRecord.verifyStatus === 'FAILED'" class="publish__warn">{{ publishRecord.message }}</div>
          </div>
        </div>
        <footer class="publish__foot">
          <button
            v-if="publishRecord"
            type="button"
            class="publish__btn publish__btn--danger"
            :disabled="unpublishing"
            @click="doUnpublish"
          >{{ unpublishing ? '下线中…' : '下线' }}</button>
          <span class="publish__spacer"></span>
          <button type="button" class="publish__btn" @click="closePublish">关闭</button>
          <button type="button" class="publish__btn publish__btn--primary" :disabled="publishing" @click="doPublish">
            {{ publishing ? '发布中…' : '发布' }}
          </button>
        </footer>
      </section>
    </div>
  </aside>
</template>

<style scoped lang="scss">
.app-preview {
  /* 侧栏内的一块面板:定位与宽度由 ChatView 的 .chat__dock 负责(不覆盖聊天区) */
  position: relative;
  width: 100%;
  height: 100%;
  min-width: 0;
  display: flex;
  flex-direction: column;
  background: var(--bg-elevated, #ffffff);
}

.app-preview__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 12px 16px;
  border-bottom: 1px solid var(--accent-border, #e5eaf3);
  flex: none;
}

.app-preview__title {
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

.app-preview__dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  flex: none;
  background: var(--text, #0f172a);
  box-shadow: 0 0 0 3px rgba(15, 23, 42, 0.12);
}

.app-preview__badge {
  flex: none;
  font-size: 11px;
  padding: 2px 6px;
  border-radius: 999px;
  background: var(--ai-fill-2, rgba(15, 23, 42, 0.06));
  color: var(--text-secondary, #475569);
}

.app-preview__actions {
  display: flex;
  gap: 8px;
  flex: none;
}

.app-preview__btn {
  border: 1px solid var(--accent-border, #dbe3f0);
  background: transparent;
  color: var(--text-secondary, #475569);
  border-radius: 8px;
  padding: 4px 10px;
  font-size: 12px;
  cursor: pointer;
  transition: all 0.15s ease;

  &:hover {
    color: var(--text, #0f172a);
    border-color: var(--border-strong, #cbd5e1);
  }
}

/* 助手入口的选中态:与其它按钮同形,只换描边与文字色 */
.app-preview__btn.is-active {
  color: var(--accent, #165dff);
  border-color: var(--accent, #165dff);
}

.app-preview__body {
  position: relative;
  flex: 1;
  min-height: 0;
  background: #ffffff;
}

.app-preview__frame {
  width: 100%;
  height: 100%;
  border: none;
  background: #ffffff;
}

/*
  助手浮窗:压在 iframe 之上、贴底,高度取面板的 62%。
  刻意不做成「切换标签」:使用者要一边看应用一边问助手,切走就看不到页面了。
*/
.app-preview__assistant {
  position: absolute;
  left: 0;
  right: 0;
  bottom: 0;
  height: 62%;
  min-height: 220px;
  z-index: 5;
  display: flex;
  flex-direction: column;
  background: var(--bg-elevated, #ffffff);
  box-shadow: 0 -6px 24px rgba(15, 23, 42, 0.12);
}

.app-preview__loading,
.app-preview__error {
  height: 100%;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 24px;
  text-align: center;
  font-size: 13px;
  line-height: 1.8;
  color: var(--text-secondary, #64748b);
}

.app-preview__error {
  color: #b91c1c;
}

/* ---------- 发布弹层 ---------- */
.publish {
  position: absolute;
  inset: 0;
  z-index: 20;
  display: flex;
  align-items: flex-start;
  justify-content: center;
  padding: 24px 16px;
  background: rgba(15, 23, 42, 0.28);
  backdrop-filter: blur(2px);
}

.publish__card {
  width: 100%;
  max-width: 420px;
  border-radius: 14px;
  background: var(--bg-elevated, #ffffff);
  border: 1px solid var(--accent-border, #e5eaf3);
  box-shadow: 0 12px 32px rgba(15, 23, 42, 0.16);
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

.publish__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 12px 14px;
  border-bottom: 1px solid var(--accent-border, #e5eaf3);
  font-size: 14px;
  color: var(--text-primary, #0f172a);
}

.publish__close {
  border: none;
  background: transparent;
  color: var(--text-secondary, #64748b);
  font-size: 13px;
  cursor: pointer;
  padding: 2px 6px;
  border-radius: 6px;

  &:hover { color: var(--text, #0f172a); background: var(--ai-fill-2, rgba(15, 23, 42, 0.06)); }
}

.publish__body {
  padding: 14px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.publish__label { font-size: 12px; color: var(--text-secondary, #64748b); }

.publish__input { display: flex; align-items: center; gap: 6px; }

.publish__field {
  flex: 1;
  min-width: 0;
  height: 34px;
  padding: 0 10px;
  border-radius: 8px;
  border: 1px solid var(--accent-border, #dbe3f0);
  background: transparent;
  color: var(--text-primary, #0f172a);
  font-size: 13px;
  outline: none;

  &:focus { border-color: var(--border-strong, #94a3b8); }
  &:disabled { opacity: 0.6; }
}

.publish__suffix { flex: none; font-size: 12px; color: var(--text-secondary, #64748b); }

.publish__tip {
  margin: 0;
  font-size: 11.5px;
  line-height: 1.7;
  color: var(--text-secondary, #64748b);

  b { color: var(--text-primary, #0f172a); }
  code {
    font-size: 11px;
    padding: 0 4px;
    border-radius: 4px;
    background: var(--ai-fill-2, rgba(15, 23, 42, 0.06));
  }
}

.publish__tip--dim { color: var(--text-tertiary, #94a3b8); }

.publish__record {
  margin-top: 2px;
  padding: 10px 12px;
  border-radius: 10px;
  border: 1px solid var(--accent-border, #e5eaf3);
  background: var(--ai-fill-1, rgba(15, 23, 42, 0.03));
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.publish__row { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }

.publish__url {
  font-size: 12.5px;
  color: var(--text-primary, #0f172a);
  word-break: break-all;
}

.publish__mini {
  border: 1px solid var(--accent-border, #dbe3f0);
  background: transparent;
  color: var(--text-secondary, #475569);
  border-radius: 7px;
  padding: 2px 8px;
  font-size: 11.5px;
  cursor: pointer;
  text-decoration: none;

  &:hover { color: var(--text, #0f172a); }
}

.publish__meta { font-size: 11.5px; color: var(--text-secondary, #94a3b8); }
.publish__ok { font-size: 11.5px; color: #0f7b3f; }
.publish__warn { font-size: 11.5px; line-height: 1.7; color: #b45309; }

.publish__foot {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 12px 14px;
  border-top: 1px solid var(--accent-border, #e5eaf3);
}

.publish__spacer { flex: 1; }

.publish__btn {
  border: 1px solid var(--accent-border, #dbe3f0);
  background: transparent;
  color: var(--text-secondary, #475569);
  border-radius: 8px;
  padding: 6px 14px;
  font-size: 12.5px;
  cursor: pointer;
  transition: all 0.15s ease;

  &:hover { color: var(--text, #0f172a); }
  &:disabled { opacity: 0.6; cursor: default; }
}

.publish__btn--primary {
  background: var(--text, #0f172a);
  border-color: var(--text, #0f172a);
  color: #fff;

  &:hover { color: #fff; opacity: 0.9; }
}

.publish__btn--danger {
  border-color: rgba(185, 28, 28, 0.35);
  color: #b91c1c;

  &:hover { color: #b91c1c; background: rgba(185, 28, 28, 0.06); }
}
</style>
