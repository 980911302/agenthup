<script setup>
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { openApp } from '../api/app'

/**
 * 会话/项目绑定应用的右侧预览面板。
 *
 * 宿主职责:向 iframe 里的应用注入数据上下文 —— 应用发 `agenthub-app:hello`,
 * 本面板校验消息来源是当前 iframe 后回发 `agenthub-app:context`(令牌/apiBase/schema)。
 * 应用侧 SDK 见模板 src/data.ts;服务端契约见 docs/应用模块.md §4。
 */
const props = defineProps({
  visible: { type: Boolean, default: false },
  app: { type: Object, default: null },
  sessionId: { type: String, default: '' }
})
const emit = defineEmits(['close', 'opened'])

const frameRef = ref(null)
const frameSrc = ref('')
const frameKey = ref(0)
const loading = ref(false)
const errorText = ref('')
const openResult = ref(null)

function apiBase() {
  return import.meta.env.VITE_APP_BASE_API || ''
}

async function loadPreview() {
  const appId = props.app?.appId
  if (!props.visible || !appId) return
  loading.value = true
  errorText.value = ''
  frameSrc.value = ''
  openResult.value = null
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
}

/** 宿主握手:校验来源是当前 iframe,再注入应用数据上下文 */
function onMessage(event) {
  const frame = frameRef.value
  const result = openResult.value
  if (!frame || !result || event.source !== frame.contentWindow) return
  const payload = event.data || {}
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

watch(() => [props.visible, props.app?.appId], ([visible]) => {
  if (visible) void loadPreview()
})

onMounted(() => window.addEventListener('message', onMessage))
onBeforeUnmount(() => window.removeEventListener('message', onMessage))

defineExpose({ reload })
</script>

<template>
  <aside v-if="visible && app" class="app-preview" aria-label="应用预览">
    <header class="app-preview__header">
      <div class="app-preview__title">
        <span class="app-preview__dot"></span>
        <strong :title="app.appName">{{ app.appName || ('应用 #' + app.appId) }}</strong>
        <span class="app-preview__badge">预览</span>
      </div>
      <div class="app-preview__actions">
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
    </div>
  </aside>
</template>

<style scoped lang="scss">
.app-preview {
  position: fixed;
  top: 0;
  right: 0;
  bottom: 0;
  z-index: 30;
  width: min(46vw, 760px);
  min-width: 380px;
  display: flex;
  flex-direction: column;
  background: var(--bg-elevated, #ffffff);
  border-left: 1px solid var(--accent-border, #dbe3f0);
  box-shadow: -10px 0 36px rgba(15, 23, 42, 0.14);

  @media (max-width: 900px) {
    width: 100vw;
    min-width: 0;
  }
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
  background: var(--accent, #2563eb);
  box-shadow: 0 0 0 3px var(--accent-weak, rgba(37, 99, 235, 0.15));
}

.app-preview__badge {
  flex: none;
  font-size: 11px;
  padding: 2px 6px;
  border-radius: 999px;
  background: var(--accent-weak, rgba(37, 99, 235, 0.12));
  color: var(--accent, #2563eb);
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
    color: var(--accent, #2563eb);
    border-color: var(--accent, #2563eb);
  }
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
</style>
