<script setup>
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { openApp, getAppPublish, publishApp, unpublishApp, buildApp } from '../api/app'
import { toast, confirmDanger } from '@agenthub-cloud/ui'
import AppAssistantPanel from './AppAssistantPanel.vue'
import AppFilesPanel from './AppFilesPanel.vue'
import AppMorePanel from './AppMorePanel.vue'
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
  /**
   * 纯净模式:只留应用本身(没有顶栏、没有助手浮窗)。
   *
   * <p>给「在新窗口打开预览」用(`#/preview/{appId}`):那一页就是给人看/给客户看的应用,
   * 顶栏那一排发布/刷新/收起对它没有意义。iframe 数据上下文握手、错误态、刷新遮罩
   * 仍然复用本组件 —— 另写一份必然走偏。
   */
  bare: { type: Boolean, default: false }
})
const emit = defineEmits(['close', 'opened'])

const frameRef = ref(null)
/**
 * 面板内两个模式:**预览**(应用页面,独占一屏)/ **更多**(左菜单 + 右内容)。
 *
 * <p>「更多」里是概览 / 数据 / 分析(见 AppMorePanel)—— 对齐 Lovable 的 Cloud 面。
 * 只对归属人出现:应用使用者看的是页面,不需要看表与统计。
 */
const mode = ref('preview')

/** 构建中(按钮转圈并禁用,避免并发跑两次 check.sh) */
const building = ref(false)
/** 最近一次构建的脚本输出;失败时展开给用户看 */
const buildLog = ref('')
const buildFailed = ref(false)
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

/**
 * 应用内助手上下文:由 openApp 的 assistant 段下发(agentId/projectId/sessionType)。
 * null = 该应用没有助手(存量应用)或助手已停用 —— 此时入口按钮不出现。
 */
const assistantContext = computed(() => openResult.value?.assistant || null)

function apiBase() {
  return import.meta.env.VITE_APP_BASE_API || ''
}

/**
 * 读发布状态。面板一打开就取一次 —— 顶栏「发布」按钮的高亮与发布弹层里的
 * 「当前线上」都依赖它;只在打开发布弹层时才加载,按钮就会一直是灭的。
 * 非归属人或未开启发布时会失败,静默即可(不是错误)。
 */
async function loadPublishState() {
  const appId = effectiveAppId.value
  if (!appId) return
  try {
    const res = await getAppPublish(appId)
    publishRecord.value = res?.data || null
    if (res?.publishSuffix) publishSuffix.value = res.publishSuffix
    usesAppData.value = !!res?.usesAppData
  } catch (error) {
    publishRecord.value = null
  }
}

async function loadPreview() {
  const appId = effectiveAppId.value
  if (!props.visible || !appId) return
  mode.value = 'preview'
  loading.value = true
  errorText.value = ''
  frameSrc.value = ''
  openResult.value = null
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
    // 归属人才有发布权限;非归属人调这个接口会失败,所以按 owner 判断
    if (openResult.value.owner !== false) {
      void loadPublishState()
    }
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

/**
 * 重新构建:跑一次 app/check.sh build,成功后再 reload 预览。
 *
 * <p>这里原先是 reload iframe。但「我改完了想看最新效果」要的是<b>重新出产物</b> ——
 * 产物没变的话 reload 多少次看到的都是旧页面,按钮等于没用。
 *
 * <p>构建失败不弹错误条而是展开日志面板:脚本输出里有具体哪一步挂了(类型错误/缺文件),
 * 那才是用户要看的东西,压成一行「构建失败」等于把答案丢了。
 */
async function rebuild() {
  if (building.value || !effectiveAppId.value) return
  building.value = true
  buildLog.value = ''
  buildFailed.value = false
  try {
    const res = await buildApp(effectiveAppId.value)
    const data = res?.data || {}
    buildLog.value = String(data.log || '')
    buildFailed.value = !data.success
    if (data.success) {
      // 产物换了,iframe 必须重新取一次,否则还是旧页面
      await loadPreview()
    }
  } catch (e) {
    buildFailed.value = true
    buildLog.value = e?.message || '构建请求失败'
  } finally {
    building.value = false
  }
}

/**
 * 在新窗口打开预览(对齐 baize 的「全屏预览」)。
 *
 * <p>不能直接把 iframe 那个地址 window.open 出去:应用要靠**宿主注入上下文**
 * (hello → context,含 appToken/schema)才能读数据,独立窗口里没有宿主,应用会报
 * 「没有拿到宿主上下文」。所以开的是本 SPA 的一个路由(`#/preview/{appId}`),
 * 由那个页面自己调 openApp 换新票据、再当宿主。
 */
function openInWindow() {
  const appId = effectiveAppId.value
  if (!appId) return
  const { origin, pathname } = globalThis.location
  globalThis.open(`${origin}${pathname}#/preview/${appId}`, '_blank', 'noopener')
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
/**
 * 这个应用建过数据表 —— 发布成公网站点后读写都能用,但没有任何身份校验。
 *
 * <p>公网页没有平台身份,平台按域名认出应用后就代打请求(见 AppPublicDataProxy),
 * 不管请求的人是谁。所以「谁都能改」这件事必须在发布前说清楚 ——
 * 这不是缺陷,是让应用自己做登录注册的前提,但得让人知道自己正在发布什么。
 */
const usesAppData = ref(false)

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
    usesAppData.value = !!res?.usesAppData
    if (!publishDomain.value && publishRecord.value?.subdomain) {
      publishDomain.value = publishRecord.value.subdomain
    }
  }).catch(() => {}).finally(() => { publishLoading.value = false })
}

/** 复制文本:优先 clipboard,非安全上下文(局域网 http)退化成选中复制 */
async function copyText(text) {
  if (!text) return false
  try {
    if (navigator.clipboard?.writeText) {
      await navigator.clipboard.writeText(text)
      return true
    }
    const el = document.createElement('textarea')
    el.value = text
    el.style.position = 'fixed'
    el.style.opacity = '0'
    document.body.appendChild(el)
    el.select()
    const ok = document.execCommand('copy')
    document.body.removeChild(el)
    return ok
  } catch (error) {
    return false
  }
}

async function copyPublishUrl() {
  if (await copyText(publishRecord.value?.entryUrl)) {
    toast('已复制公网地址')
  } else {
    toast('复制失败,请手动复制')
  }
}

/**
 * 内部协作链接:登录态打开,**有助手、有数据**,各自独立(与公网发布是两套东西)。
 *
 * <p>公网域名那边是匿名静态快照(`/ai/app/site/**` 原样吐文件),没有宿主就没有助手,
 * 也没有数据令牌 —— 所以这条链路只能放在这里给,不能指望公网地址上有助手。
 */
const internalLink = computed(() => {
  const appId = effectiveAppId.value
  if (!appId) return ''
  const { origin, pathname } = globalThis.location
  return `${origin}${pathname}#/app/${appId}`
})

/** 复制成功后的短暂反馈(1.6s 复原) */
const linkCopied = ref(false)
let linkCopiedTimer = null

async function copyInternalLink() {
  if (!(await copyText(internalLink.value))) {
    toast('复制失败,请手动选中复制')
    return
  }
  linkCopied.value = true
  if (linkCopiedTimer) clearTimeout(linkCopiedTimer)
  linkCopiedTimer = setTimeout(() => { linkCopied.value = false }, 1600)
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

/** 发布状态芯片的文案与配色 */
const verifyText = computed(() => {
  const status = publishRecord.value?.verifyStatus
  if (status === 'OK') return '已上线'
  if (status === 'FAILED') return '探测异常'
  return '待确认'
})

const verifyClass = computed(() => {
  const status = publishRecord.value?.verifyStatus
  if (status === 'OK') return 'app-chip--ok'
  if (status === 'FAILED') return 'app-chip--warn'
  return ''
})

onMounted(() => window.addEventListener('message', onMessage))
onBeforeUnmount(() => {
  if (linkCopiedTimer) clearTimeout(linkCopiedTimer)
  window.removeEventListener('message', onMessage)
  // 面板销毁:摘掉页面桥并让在途请求失败,避免助手工具挂在一个已经没了的页面
  failPendingCalls('应用预览已关闭')
  unbindAppPageCaller()
})

defineExpose({ reload })
</script>

<template>
  <aside v-if="visible && effectiveAppId" class="app-preview" :class="{ 'is-bare': bare }" aria-label="应用预览">
    <header v-if="!bare" class="app-preview__header">
      <div class="app-preview__title">
        <span class="app-preview__dot" :class="{ 'is-busy': loading }"></span>
        <strong :title="appName">{{ appName }}</strong>

        <!-- 归属人:两页切换;非归属人(分享链接打开的人)只有预览,保留原来的徽标 -->
        <!-- 模式切换:选中的那个带文字,未选中的只留图标(对齐 Lovable 顶栏,省宽度) -->
        <div v-if="openResult && isOwner" class="app-preview__tabs" role="tablist" aria-label="预览与更多">
          <button
            type="button"
            role="tab"
            class="app-preview__tab"
            :class="{ 'is-on': mode === 'preview' }"
            :aria-selected="mode === 'preview'"
            :title="mode === 'preview' ? undefined : '预览应用'"
            @click="mode = 'preview'"
          >
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
              <circle cx="12" cy="12" r="9"/><path d="M3 12h18M12 3a15 15 0 0 1 0 18 15 15 0 0 1 0-18z"/>
            </svg>
            <span v-if="mode === 'preview'">预览</span>
          </button>
          <button
            type="button"
            role="tab"
            class="app-preview__tab"
            :class="{ 'is-on': mode === 'files' }"
            :aria-selected="mode === 'files'"
            :title="mode === 'files' ? undefined : '文件:智能体写的源码(只读)'"
            @click="mode = 'files'"
          >
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
              <path d="M14 3H7a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V8z"/><path d="M14 3v5h5"/>
            </svg>
            <span v-if="mode === 'files'">文件</span>
          </button>
          <button
            type="button"
            role="tab"
            class="app-preview__tab"
            :class="{ 'is-on': mode === 'more' }"
            :aria-selected="mode === 'more'"
            :title="mode === 'more' ? undefined : '更多:概览 / 数据 / 分析'"
            @click="mode = 'more'"
          >
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
              <path d="M12 3l9 5-9 5-9-5 9-5z"/><path d="M3 13l9 5 9-5"/>
            </svg>
            <span v-if="mode === 'more'">更多</span>
          </button>
        </div>
        <span v-else class="app-preview__badge">预览</span>
      </div>

      <div class="app-preview__actions">
        <!-- 预览模式:发布 / 新窗口 / 刷新 / 关闭;更多模式只留关闭(那些动作对概览没有意义) -->
        <template v-if="mode === 'preview'">
          <button
            v-if="isOwner"
            type="button"
            class="app-publish-btn"
            :class="{ 'is-published': !!publishRecord }"
            :title="publishRecord ? '已发布,点开管理' : '发布到公网域名'"
            @click="openPublish"
          >
            <span class="app-publish-btn__dot" aria-hidden="true"></span>
            <span>{{ publishRecord ? '已发布' : '发布' }}</span>
          </button>

          <button type="button" class="icon-btn" title="在新窗口打开预览(独立页面,只有应用本身)" aria-label="在新窗口打开" @click="openInWindow">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
              <path d="M14 4h6v6M20 4l-9 9"/>
              <path d="M18 13v5a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V8a2 2 0 0 1 2-2h5"/>
            </svg>
          </button>

          <button
            type="button"
            class="icon-btn"
            :title="building ? '正在构建…' : '重新构建(在工作区执行 check.sh build),完成后自动刷新预览'"
            aria-label="重新构建"
            :disabled="building || loading"
            @click="rebuild"
          >
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" :class="{ 'is-spinning': building }">
              <path d="M20 11a8 8 0 1 0-2.34 6M20 5v6h-6"/>
            </svg>
          </button>
        </template>

        <button type="button" class="icon-btn" title="收起预览" aria-label="收起" @click="emit('close')">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
            <path d="M6 6l12 12M18 6L6 18"/>
          </svg>
        </button>
      </div>
    </header>

    <div class="app-preview__body">
      <div v-show="mode === 'preview'" class="app-preview__stage">
      <div v-if="errorText" class="app-preview__error" role="alert">{{ errorText }}</div>

      <!-- 构建失败:展开脚本输出。保留尾部(服务端已截),结论与报错都在末尾 -->
      <div v-if="buildFailed && buildLog" class="app-preview__buildlog" role="alert">
        <header class="app-preview__buildlog-head">
          <strong>构建失败</strong>
          <button type="button" class="icon-btn" title="关闭" aria-label="关闭" @click="buildFailed = false">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
              <path d="M6 6l12 12M18 6L6 18"/>
            </svg>
          </button>
        </header>
        <pre class="app-preview__buildlog-body">{{ buildLog }}</pre>
      </div>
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
      <div v-else class="app-preview__loading">
        <span class="spinner" aria-hidden="true"></span>
        <span>正在准备预览…</span>
      </div>

      <!-- 刷新时的轻遮罩:不白屏,但让人知道正在重新加载 -->
      <Transition name="app-fade">
        <div v-if="loading && frameSrc" class="app-preview__veil">
          <span class="spinner" aria-hidden="true"></span>
        </div>
      </Transition>
      </div>

      <!-- 文件:源码树(只读)。与预览平级 —— 看代码和看页面是两件常并排做的事,
           埋进「更多」要多点一次,所以提到顶栏 -->
      <AppFilesPanel v-if="mode === 'files'" :app-id="effectiveAppId" :active="mode === 'files'" />

      <!-- 更多:概览 / 数据 / 分析(左菜单 + 右内容,仅归属人) -->
      <AppMorePanel
        v-if="mode === 'more'"
        :app-id="effectiveAppId"
        :active="mode === 'more'"
        :app-name="appName"
        :publish-record="publishRecord"
        @open-publish="openPublish"
        @open-files="mode = 'files'"
      />

      <!--
        应用内助手:常驻在应用右下角(圆形气泡),展开成浮卡 —— 对齐 baize 的 AppAssistant,
        它是 iframe 的兄弟节点,不需要顶栏开关。没有助手时组件自己什么都不渲染。

        **纯净模式也要挂**:baize 的全屏预览页(`LightAppHost` + `AppAssistant`)同样带助手,
        它只在匿名打开时才不挂。我们这一页是登录用户开的(preview 票据),助手本来就按
        调用者解析(每人一个运行项目),没有理由摘掉 —— 之前这里跟着顶栏一起隐藏是错的。
        页面桥(页面读取/操作/截图)在 bare 下照常绑定,所以助手的页面工具在这儿同样可用。
      -->
      <AppAssistantPanel :assistant="assistantContext" :app-name="appName" />
    </div>

    <!-- 发布 -->
    <Transition name="app-modal">
      <div v-if="publishOpen" class="app-modal" @click.self="closePublish">
        <section class="app-sheet" data-dialog-surface role="dialog" aria-modal="true" aria-label="发布应用">
          <header class="app-sheet__head">
            <span class="app-sheet__icon" aria-hidden="true">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
                <circle cx="12" cy="12" r="9"/>
                <path d="M3 12h18M12 3a15 15 0 0 1 0 18 15 15 0 0 1 0-18z"/>
              </svg>
            </span>
            <div class="app-sheet__titles">
              <strong>{{ publishRecord ? '管理发布' : '发布到公网' }}</strong>
              <p>把当前构建产物发布成一个公网 HTTPS 站点</p>
            </div>
            <button type="button" class="app-sheet__close" aria-label="关闭" @click="closePublish">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round">
                <path d="M6 6l12 12M18 6L6 18"/>
              </svg>
            </button>
          </header>

          <div class="app-sheet__body">
            <div v-if="publishLoading" class="app-sheet__loading">
              <span class="spinner" aria-hidden="true"></span>
              <span>正在读取发布状态…</span>
            </div>

            <template v-else>
              <div class="app-sheet__section">
                <span class="app-sheet__label">内部协作链接(登录后可用,带助手)</span>
                <div class="app-sheet__row">
                  <div class="app-field app-field--link">
                    <input
                      class="app-field__input"
                      :value="internalLink"
                      readonly
                      spellcheck="false"
                      @focus="$event.target.select()"
                    />
                  </div>
                  <button type="button" class="app-btn app-btn--primary" @click="copyInternalLink">
                    <svg v-if="linkCopied" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                      <path d="M4 12.5l5 5L20 6.5"/>
                    </svg>
                    <svg v-else viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                      <rect x="9" y="9" width="11" height="11" rx="2"/>
                      <path d="M5 15V5a2 2 0 0 1 2-2h8"/>
                    </svg>
                    <span>{{ linkCopied ? '已复制' : '复制' }}</span>
                  </button>
                </div>
                <p class="app-hint">
                  同平台<b>已登录</b>的人打开就能用,<b>每人有自己的助手与历史</b>(互不可见)。
                  没登录会先去登录,登录后自动回到这个应用。
                </p>
              </div>

              <div v-if="usesAppData" class="app-sheet__section app-sheet__warn">
                <div class="app-sheet__warn-head">
                  <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                    <path d="M12 9v4"/><path d="M12 17h.01"/>
                    <path d="M10.3 3.9L2.4 17.5A2 2 0 0 0 4.1 20.5h15.8a2 2 0 0 0 1.7-3L13.7 3.9a2 2 0 0 0-3.4 0z"/>
                  </svg>
                  <span>公网版没有登录:谁都能看,也能改</span>
                </div>
                <p class="app-hint">
                  这个应用用了数据表,公网版读写都能用。但公网页没有平台身份,
                  <b>平台这一层不做鉴权</b> —— 拿到链接的任何人都能读、也能改这些数据。
                  要限制谁能动,在<b>应用里自己做登录注册</b>;
                  只想给特定的人用、又不想自己做登录,就改发上面的<b>内部协作链接</b>。
                </p>
              </div>

              <div class="app-sheet__section">
                <label class="app-sheet__label" for="publish-domain">域名前缀</label>
                <div class="app-field">
                  <input
                    id="publish-domain"
                    v-model="publishDomain"
                    class="app-field__input"
                    placeholder="my-notes"
                    maxlength="40"
                    :disabled="publishing || unpublishing"
                    @keyup.enter="doPublish"
                  />
                  <span class="app-field__suffix">.{{ publishSuffix }}</span>
                </div>
                <p class="app-hint">
                  小写字母、数字、连字符,长度 3~40。
                  <template v-if="publishDomain">
                    发布后访问 <b class="app-link">https://{{ publishDomain }}.{{ publishSuffix }}/</b>
                  </template>
                </p>
              </div>

              <div v-if="publishRecord" class="app-sheet__section app-sheet__record">
                <div class="app-sheet__row">
                  <span class="app-sheet__label">当前线上</span>
                  <span class="app-chip" :class="verifyClass">{{ verifyText }}</span>
                </div>
                <div class="app-sheet__row">
                  <a class="app-link" :href="publishRecord.entryUrl" target="_blank" rel="noopener">{{ publishRecord.entryUrl }}</a>
                  <button type="button" class="app-btn app-btn--ghost" title="复制公网地址" @click="copyPublishUrl">
                    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                      <rect x="9" y="9" width="11" height="11" rx="2"/>
                      <path d="M5 15V5a2 2 0 0 1 2-2h8"/>
                    </svg>
                  </button>
                </div>
                <p class="app-hint">
                  版本 {{ publishRecord.appVersion || '—' }} · {{ publishRecord.fileCount || 0 }} 个文件。
                  公网站点是<b>匿名静态页</b>:谁都能打开,但没有登录身份,也<b>没有助手</b> —— 要带助手请用上面的内部链接。
                </p>
                <p v-if="publishRecord.verifyStatus === 'FAILED'" class="app-warn">{{ publishRecord.message }}</p>
              </div>

              <p class="app-hint app-hint--dim">
                发布的是 <code>app/dist</code> 快照:代码改过后先让智能体执行 <code>sh check.sh build</code>,再发布一次覆盖线上。
              </p>
            </template>
          </div>

          <footer class="app-sheet__foot">
            <button
              v-if="publishRecord"
              type="button"
              class="app-btn app-btn--danger"
              :disabled="unpublishing || publishing"
              @click="doUnpublish"
            >
              <span v-if="unpublishing" class="spinner spinner--sm" aria-hidden="true"></span>
              <span>{{ unpublishing ? '下线中…' : '下线' }}</span>
            </button>
            <span class="app-sheet__spacer"></span>
            <button type="button" class="app-btn" :disabled="publishing || unpublishing" @click="closePublish">关闭</button>
            <button
              type="button"
              class="app-btn app-btn--primary"
              :disabled="publishing || unpublishing || !publishDomain"
              @click="doPublish"
            >
              <span v-if="publishing" class="spinner spinner--sm" aria-hidden="true"></span>
              <span>{{ publishing ? '发布中…' : (publishRecord ? '重新发布' : '发布') }}</span>
            </button>
          </footer>
        </section>
      </div>
    </Transition>
  </aside>
</template>
<style scoped lang="scss">
.app-preview {
  /* 侧栏内的一块面板:定位与宽度由 ChatView 的 .chat__dock 负责(不覆盖聊天区) */
  position: relative;
  /* 「更多」里的左菜单靠容器查询决定是否收成图标条 —— 跟着拖出来的宽度走,不跟视口 */
  container-type: inline-size;
  width: 100%;
  height: 100%;
  min-width: 0;
  display: flex;
  flex-direction: column;
  background: var(--bg-elevated, #ffffff);
}

/* 纯净预览窗口:整页只有应用 */
.app-preview.is-bare {
  background: #ffffff;

  .app-preview__body { background: #ffffff; }
}

/* 预览 / 数据 分段:两页宽度稳定,不跟着文字长度抖 */
/* 发布主按钮:预览模式下唯一带文字的实心按钮,Lovable 的「发布」同款语义 */
.app-publish-btn {
  flex: none;
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 26px;
  padding: 0 11px 0 9px;
  border: none;
  border-radius: 999px;
  background: var(--accent-gradient, linear-gradient(135deg, #3b82f6 0%, #2563eb 100%));
  color: #ffffff;
  font-size: 11.5px;
  font-weight: 600;
  cursor: pointer;
  box-shadow: 0 2px 8px rgba(37, 99, 235, 0.28);
  transition:
    transform 140ms var(--ease-out, ease-out),
    box-shadow 160ms var(--ease-out, ease-out),
    opacity 140ms var(--ease-out, ease-out);

  &:hover { transform: translateY(-1px); box-shadow: 0 4px 12px rgba(37, 99, 235, 0.36); }
  &:active { transform: scale(0.97); }

  &.is-published {
    background: var(--ai-card-off, #f7faff);
    color: var(--accent, #2563eb);
    box-shadow: inset 0 0 0 1px var(--accent-border, rgba(37, 99, 235, 0.28));

    .app-publish-btn__dot { background: var(--ok, #16a34a); box-shadow: 0 0 0 3px rgba(22, 163, 74, 0.16); }
  }

  &:focus-visible { outline: 2px solid var(--accent, #2563eb); outline-offset: 2px; }
}

.app-publish-btn__dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #ffffff;
  box-shadow: 0 0 0 3px rgba(255, 255, 255, 0.28);
}

.app-preview__tabs {
  flex: none;
  display: inline-flex;
  padding: 2px;
  gap: 2px;
  border-radius: 999px;
  background: var(--ai-card-off, #f7faff);
  border: 1px solid var(--ai-border-2, rgba(30, 64, 175, 0.12));

  .app-preview__tab {
    display: inline-flex;
    align-items: center;
    gap: 5px;
    height: 22px;
    padding: 0 8px;
    border: none;
    border-radius: 999px;
    background: transparent;
    font-size: 11px;
    font-weight: 500;
    line-height: 1;
    color: var(--ai-text3, #8795a8);
    cursor: pointer;

    svg { width: 13px; height: 13px; }
    transition:
      background-color 140ms var(--ease-out, ease-out),
      color 140ms var(--ease-out, ease-out),
      box-shadow 140ms var(--ease-out, ease-out);

    &:hover { color: var(--ai-text2, #475569); }

    &.is-on {
      background: var(--ai-sheet-bg, #ffffff);
      color: var(--accent, #2563eb);
      box-shadow: 0 1px 2px rgba(15, 23, 42, 0.08);
    }

    &:focus-visible {
      outline: 2px solid var(--accent, #2563eb);
      outline-offset: 1px;
    }
  }
}

.app-preview__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 0 16px;
  border-bottom: 1px solid var(--accent-border, #e5eaf3);
  /*
   * 高度写死 58px,与聊天区头部(.chat__conversation-header 的 height: 58px)一致。
   *
   * 这两块是并排的兄弟容器、顶边同一起点,所以只要高度一样,两条底边就连成一条直线。
   * 原先这里用 padding + flex: none 让内容撑高,算出来 53px 左右 —— 比左边矮 5px,
   * 表现就是「中间那条横线左右错位」。改高度前先看一眼聊天区那个值。
   */
  height: 58px;
  flex: 0 0 58px;
}

.app-preview__title {
  display: flex;
  align-items: center;
  gap: 8px;
  /* 独占剩余宽度:应用名很长时靠它省略,而不是把右侧动作挤出去 */
  flex: 1;
  min-width: 0;
  font-size: 14px;
  color: var(--text-primary, #0f172a);

  strong {
    flex: 0 1 auto;
    min-width: 0;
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

.app-preview__dot.is-busy {
  background: var(--accent, #2563eb);
  animation: app-dot-pulse 1.1s var(--ease-standard, ease-in-out) infinite;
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
  flex: none;
  display: flex;
  align-items: center;
  gap: 2px;
  flex: none;
}

.icon-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 28px;
  height: 28px;
  padding: 0;
  border: none;
  border-radius: var(--radius-sm, 8px);
  background: transparent;
  color: var(--ai-text2, #475569);
  cursor: pointer;
  transition:
    background-color var(--duration-fast, 140ms) var(--ease-out, ease-out),
    color var(--duration-fast, 140ms) var(--ease-out, ease-out),
    transform var(--duration-fast, 140ms) var(--ease-out, ease-out);

  svg {
    width: 17px;
    height: 17px;
    display: block;
  }

  &:hover:not(:disabled) {
    background: var(--ai-hover, rgba(37, 99, 235, 0.06));
    color: var(--ai-text, #0f172a);
  }

  &:active:not(:disabled) {
    transform: scale(0.92);
  }

  &:focus-visible {
    outline: 2px solid var(--accent, #2563eb);
    outline-offset: 1px;
  }

  &:disabled {
    opacity: 0.45;
    cursor: default;
  }

  /* 选中(助手已开 / 应用已发布):弱强调,不整块填充 */
  &.is-active {
    color: var(--accent, #2563eb);
    background: var(--accent-weak, rgba(37, 99, 235, 0.1));
  }
}

/* 刷新中让图标转起来 */
.icon-btn svg.is-spinning {
  animation: app-spin 0.9s linear infinite;
}

.app-preview__body {
  position: relative;
  flex: 1;
  min-height: 0;
  background: #ffffff;
  display: flex;
  flex-direction: column;
}

/* 预览页(iframe/错误/遮罩)整块收纳:切到数据页时只 display:none,
   iframe 不卸载 —— 切回来不重新加载、不丢页面状态 */
.app-preview__stage {
  position: absolute;
  inset: 0;
  display: flex;
  flex-direction: column;
}

.app-preview__frame {
  width: 100%;
  height: 100%;
  border: none;
  background: #ffffff;

  /* 助手浮卡拖动/缩放期间:iframe 是独立文档,会把指针事件全部吞掉(光标也会跳成应用自己的)。
     指针已经通过 setPointerCapture 抓住了,这里再摘掉命中测试,让整段拖拽都留在本文档里。 */
  html.is-ia-dragging & {
    pointer-events: none;
  }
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
  color: var(--ai-text2, #64748b);
}

/* 首次加载:图标 + 文案竖排,与聊天区的等待态一致 */
.app-preview__loading {
  flex-direction: column;
  gap: 12px;
}

/* 重新加载时的轻遮罩:不白屏,但让人知道在忙 */
.app-preview__veil {
  position: absolute;
  inset: 0;
  z-index: 4;
  display: flex;
  align-items: center;
  justify-content: center;
  background: var(--ai-surface-glass, rgba(255, 255, 255, 0.72));
  backdrop-filter: blur(1.5px);
}

.app-preview__error {
  color: #b91c1c;
}

/* ============================================================
   发布弹层的壳(整套 app-modal / app-sheet 样式)
   动效走项目既有的 app-modal 过渡(见 style.css),卡片加 data-dialog-surface
   ============================================================ */
.app-modal {
  position: absolute;
  inset: 0;
  z-index: 20;
  display: flex;
  align-items: flex-start;
  justify-content: center;
  padding: 20px 14px;
  overflow-y: auto;
  background: var(--ai-overlay, rgba(15, 23, 42, 0.32));
  backdrop-filter: blur(3px);
}

.app-sheet {
  width: 100%;
  max-width: 440px;
  display: flex;
  flex-direction: column;
  border-radius: var(--radius-xl, 20px);
  border: 1px solid var(--ai-border-2, rgba(30, 64, 175, 0.12));
  background: var(--ai-sheet-bg, #ffffff);
  box-shadow: 0 18px 48px rgba(15, 23, 42, 0.22), var(--shadow-card, 0 1px 3px rgba(30, 64, 175, 0.06));
  overflow: hidden;
}

.app-sheet__head {
  display: flex;
  align-items: flex-start;
  gap: 12px;
  padding: 16px 16px 13px;
  border-bottom: 1px solid var(--ai-border-2, rgba(30, 64, 175, 0.12));
}

.app-sheet__icon {
  flex: none;
  width: 34px;
  height: 34px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border-radius: var(--radius, 12px);
  background: var(--accent-weak, rgba(37, 99, 235, 0.1));
  color: var(--accent, #2563eb);

  svg { width: 18px; height: 18px; }
}

.app-sheet__titles {
  flex: 1;
  min-width: 0;

  strong {
    display: block;
    font-size: 14px;
    color: var(--ai-text, #0f172a);
  }

  p {
    margin: 3px 0 0;
    font-size: 12px;
    line-height: 1.6;
    color: var(--ai-text3, #64748b);
  }
}

.app-sheet__close {
  flex: none;
  width: 26px;
  height: 26px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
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
    color: var(--ai-text, #0f172a);
  }
}

.app-sheet__body {
  display: flex;
  flex-direction: column;
  gap: 14px;
  padding: 14px 16px;
  overflow-y: auto;
}

.app-sheet__section {
  display: flex;
  flex-direction: column;
  gap: 7px;
}

.app-sheet__section--note {
  padding: 10px 12px;
  border-radius: var(--radius, 12px);
  border: 1px solid var(--ai-border-2, rgba(30, 64, 175, 0.12));
  background: var(--ai-card-off, #f7faff);
}

.app-sheet__record {
  padding: 12px;
  border-radius: var(--radius, 12px);
  background: var(--ai-card-off, #f7faff);
}

.app-sheet__warn {
  gap: 6px;
  padding: 10px 12px;
  border: 1px solid rgba(180, 83, 9, 0.22);
  border-radius: var(--radius, 12px);
  background: rgba(245, 158, 11, 0.08);
}

.app-sheet__warn-head {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12.5px;
  font-weight: 600;
  color: #b45309;
}

.app-sheet__warn-head svg {
  flex: 0 0 15px;
  width: 15px;
  height: 15px;
}

.app-sheet__warn .app-hint {
  color: var(--ink-soft, #5b6478);
}

.app-sheet__label {
  font-size: 12px;
  font-weight: 600;
  color: var(--ai-text2, #475569);
}

.app-sheet__row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.app-sheet__spacer { flex: 1; }

.app-sheet__loading {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 10px;
  padding: 18px 0;
  font-size: 12.5px;
  color: var(--ai-text3, #64748b);
}

.app-sheet__foot {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 12px 16px;
  border-top: 1px solid var(--ai-border-2, rgba(30, 64, 175, 0.12));
  background: var(--ai-fill-1, rgba(37, 99, 235, 0.03));
}

/* ---------- 输入框:用 focus-within 让整行一起亮 ---------- */
.app-field {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 4px 4px 4px 10px;
  border: 1px solid var(--ai-border-3, rgba(30, 64, 175, 0.16));
  border-radius: var(--radius, 12px);
  background: var(--ai-input-bg, #ffffff);
  transition:
    border-color var(--duration-fast, 140ms) var(--ease-out, ease-out),
    box-shadow var(--duration-fast, 140ms) var(--ease-out, ease-out);

  &:focus-within {
    border-color: var(--accent, #2563eb);
    box-shadow: 0 0 0 3px var(--accent-weak, rgba(37, 99, 235, 0.1));
  }
}

.app-field__input {
  flex: 1;
  min-width: 0;
  border: none;
  outline: none;
  background: transparent;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 12.5px;
  color: var(--ai-text, #0f172a);

  &::placeholder {
    color: var(--ai-text3, #94a3b8);
    font-family: inherit;
  }
}

/* 链接行:输入框那侧要能撑开(与域名那一行同一个壳,只是没有后缀) */
.app-field--link {
  flex: 1;
  min-width: 0;
  padding: 6px 10px;
}

.app-field__suffix {
  flex: none;
  padding-right: 6px;
  font-size: 12px;
  color: var(--ai-text3, #64748b);
}

/* ---------- 按钮 ---------- */
.app-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  padding: 7px 13px;
  border: 1px solid var(--ai-border-3, rgba(30, 64, 175, 0.16));
  border-radius: var(--radius-sm, 8px);
  background: transparent;
  color: var(--ai-text2, #475569);
  font-size: 12.5px;
  font-weight: 500;
  cursor: pointer;
  transition:
    background-color var(--duration-fast, 140ms) var(--ease-out, ease-out),
    border-color var(--duration-fast, 140ms) var(--ease-out, ease-out),
    color var(--duration-fast, 140ms) var(--ease-out, ease-out),
    transform var(--duration-fast, 140ms) var(--ease-out, ease-out);

  svg { width: 14px; height: 14px; }

  &:hover:not(:disabled) {
    background: var(--ai-hover, rgba(37, 99, 235, 0.06));
    color: var(--ai-text, #0f172a);
  }

  &:active:not(:disabled) { transform: scale(0.97); }
  &:disabled { opacity: 0.5; cursor: default; }

  &:focus-visible {
    outline: 2px solid var(--accent, #2563eb);
    outline-offset: 1px;
  }
}

.app-btn--primary {
  border-color: transparent;
  background: var(--accent-gradient, linear-gradient(135deg, #3b82f6 0%, #2563eb 100%));
  color: #ffffff;

  &:hover:not(:disabled) {
    color: #ffffff;
    filter: brightness(1.06);
  }
}

.app-btn--ghost {
  border-color: transparent;
  padding: 4px 6px;
  color: var(--ai-text3, #64748b);

  &:hover:not(:disabled) {
    background: var(--ai-hover, rgba(37, 99, 235, 0.06));
    color: var(--accent, #2563eb);
  }
}

.app-btn--danger {
  border-color: rgba(185, 28, 28, 0.26);
  color: #b91c1c;

  &:hover:not(:disabled) {
    background: rgba(185, 28, 28, 0.08);
    color: #b91c1c;
  }
}

/* ---------- 文字 ---------- */
.app-hint {
  margin: 0;
  font-size: 12px;
  line-height: 1.7;
  color: var(--ai-text3, #64748b);
}

.app-hint--dim {
  font-size: 11.5px;
  color: var(--ai-text3, #94a3b8);
}

.app-hint code,
.app-hint--dim code {
  padding: 1px 4px;
  border-radius: 4px;
  background: var(--ai-code-bg, rgba(37, 99, 235, 0.06));
  font-family: ui-monospace, Menlo, monospace;
  font-size: 11px;
}

.app-warn {
  margin: 0;
  font-size: 11.5px;
  line-height: 1.7;
  color: #b45309;
}

.app-link {
  color: var(--accent, #2563eb);
  font-size: 12.5px;
  word-break: break-all;
  text-decoration: none;

  &:hover { text-decoration: underline; }
}

.app-chip {
  flex: none;
  padding: 1px 8px;
  border-radius: 999px;
  font-size: 11px;
  background: var(--ai-fill-2, rgba(15, 23, 42, 0.06));
  color: var(--ai-text2, #475569);
}

.app-chip--ok {
  background: rgba(15, 123, 63, 0.12);
  color: #0f7b3f;
}

.app-chip--warn {
  background: rgba(180, 83, 9, 0.12);
  color: #b45309;
}

/* ---------- 动画 ---------- */
.spinner {
  display: inline-block;
  width: 16px;
  height: 16px;
  border-radius: 50%;
  border: 2px solid currentColor;
  border-top-color: transparent;
  opacity: 0.75;
  animation: app-spin 0.75s linear infinite;
}

.spinner--sm {
  width: 12px;
  height: 12px;
  border-width: 1.5px;
}

.app-fade-enter-active,
.app-fade-leave-active {
  transition: opacity var(--duration-base, 220ms) var(--ease-out, ease-out);
}

.app-fade-enter-from,
.app-fade-leave-to {
  opacity: 0;
}

@keyframes app-dot-pulse {
  0%, 100% { opacity: 1; }
  50% { opacity: 0.3; }
}


/*
 * 构建失败的脚本输出。不压成一行错误条 —— 用户要看的就是「哪一步挂了」,
 * 而那在 tsc / vite 的多行报错里。限高 + 滚动,别把预览整个盖掉。
 */
.app-preview__buildlog {
  position: absolute;
  left: 12px;
  right: 12px;
  top: 12px;
  z-index: 6;
  max-height: 60%;
  display: flex;
  flex-direction: column;
  border: 1px solid #fecaca;
  border-radius: 10px;
  background: var(--bg-elevated, #ffffff);
  box-shadow: 0 10px 30px rgba(15, 23, 42, 0.14);
  overflow: hidden;
}

.app-preview__buildlog-head {
  flex: none;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 8px 10px 8px 12px;
  border-bottom: 1px solid var(--divider, #e2e8f0);
  color: #dc2626;
  font-size: 13px;
}

.app-preview__buildlog-body {
  flex: 1;
  min-height: 0;
  margin: 0;
  padding: 10px 12px;
  overflow: auto;
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 12px;
  line-height: 1.55;
  white-space: pre-wrap;
  word-break: break-word;
  color: var(--text, #0f172a);
}
</style>
