<script setup>
import { computed, ref, watch } from 'vue'
import { toast } from '@agenthub-cloud/ui'
import { listAppFiles, readAppFile } from '../api/app'

/**
 * 「更多 → 文件」:应用源码的只读浏览(左树 + 右内容,对齐 Lovable 的 Code 视图)。
 *
 * <p>只读是刻意的:应用是智能体写出来的,人在这里改一行、模型并不知道,下次它重写文件
 * 就又没了。要改就让智能体改;这里只是「看清楚它到底写了什么」。
 */
const props = defineProps({
  appId: { type: [Number, String], default: null },
  active: { type: Boolean, default: false }
})

const loading = ref(false)
const errorText = ref('')
const entries = ref([])
const truncated = ref(false)

/** 折叠的目录集合(默认全展开,源码树通常几十个文件) */
const collapsed = ref(new Set())
const currentPath = ref('')
const fileLoading = ref(false)
const file = ref(null)
/** 窄面板:树和内容之间切换,选中文件后整屏看内容 */
const showContent = ref(false)

const visibleEntries = computed(() => {
  if (!collapsed.value.size) return entries.value
  return entries.value.filter(item => {
    const parts = item.path.split('/')
    for (let i = 1; i < parts.length; i++) {
      if (collapsed.value.has(parts.slice(0, i).join('/'))) return false
    }
    return true
  })
})

function depthOf(path) {
  return path.split('/').length - 1
}

async function loadTree() {
  if (!props.appId) return
  loading.value = true
  errorText.value = ''
  try {
    const res = await listAppFiles(props.appId)
    const data = res?.data || {}
    entries.value = Array.isArray(data.entries) ? data.entries : []
    truncated.value = !!data.truncated
  } catch (error) {
    entries.value = []
    errorText.value = error?.msg || error?.message || '源码读取失败'
  } finally {
    loading.value = false
  }
}

function toggleDir(item) {
  const next = new Set(collapsed.value)
  if (next.has(item.path)) next.delete(item.path)
  else next.add(item.path)
  collapsed.value = next
}

async function openFile(item) {
  if (item.dir) {
    toggleDir(item)
    return
  }
  currentPath.value = item.path
  showContent.value = true
  fileLoading.value = true
  try {
    const res = await readAppFile(props.appId, item.path)
    file.value = res?.data || null
  } catch (error) {
    file.value = null
    toast(error?.msg || error?.message || '文件读取失败')
  } finally {
    fileLoading.value = false
  }
}

function backToTree() {
  showContent.value = false
}

async function copyPath() {
  if (!currentPath.value) return
  try {
    await navigator.clipboard.writeText(currentPath.value)
    toast('路径已复制')
  } catch (error) {
    toast('复制失败,请手动选中')
  }
}

watch(() => [props.active, props.appId], ([active]) => {
  if (!active) return
  file.value = null
  currentPath.value = ''
  showContent.value = false
  void loadTree()
}, { immediate: true })

const lines = computed(() => {
  const text = file.value?.text
  if (!text) return []
  return text.split('\n')
})

function sizeText(bytes) {
  const num = Number(bytes) || 0
  if (num >= 1024 * 1024) return (num / 1024 / 1024).toFixed(1) + ' MB'
  if (num >= 1024) return Math.round(num / 1024) + ' KB'
  return num + ' B'
}
</script>

<template>
  <div class="app-files" :class="{ 'is-viewing': showContent }">
    <header class="app-files__head">
      <button v-if="showContent" type="button" class="app-files__ghost" title="返回文件列表" @click="backToTree">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
          <path d="M15 5l-7 7 7 7"/>
        </svg>
        <span>文件</span>
      </button>
      <span v-else class="app-files__title">文件</span>
      <span v-if="showContent && file" class="app-files__path" :title="currentPath">{{ currentPath }}</span>
      <button type="button" class="app-files__ghost app-files__ghost--right" :disabled="loading" title="重新读取" @click="loadTree">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" :class="{ 'is-spinning': loading }">
          <path d="M20 11a8 8 0 1 0-2.34 6M20 5v6h-6"/>
        </svg>
      </button>
    </header>

    <div class="app-files__body">
      <!-- 左:源码树 -->
      <nav class="app-files__tree" aria-label="源码文件">
        <div v-if="loading && !entries.length" class="app-files__hint">正在读取…</div>
        <div v-else-if="errorText" class="app-files__hint app-files__hint--error">{{ errorText }}</div>
        <div v-else-if="!entries.length" class="app-files__hint">还没有源码</div>
        <template v-else>
          <button
            v-for="item in visibleEntries"
            :key="item.path"
            type="button"
            class="app-files__item"
            :class="{ 'is-on': item.path === currentPath, 'is-dir': item.dir }"
            :style="{ paddingLeft: 6 + depthOf(item.path) * 12 + 'px' }"
            :title="item.path"
            @click="openFile(item)"
          >
            <span class="app-files__caret" aria-hidden="true">
              <svg v-if="item.dir" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" :class="{ 'is-collapsed': collapsed.has(item.path) }">
                <path d="M6 9l6 6 6-6"/>
              </svg>
            </span>
            <span class="app-files__name">{{ item.name }}</span>
          </button>
          <p v-if="truncated" class="app-files__hint app-files__hint--dim">文件过多,只显示前 800 个</p>
        </template>
      </nav>

      <!-- 右:文件内容 -->
      <section class="app-files__view">
        <div v-if="fileLoading" class="app-files__hint">正在读取文件…</div>
        <div v-else-if="!file" class="app-files__empty">
          <p>选左边的文件查看内容</p>
          <p class="app-files__hint app-files__hint--dim">源码是只读的:要改代码,直接跟助手说</p>
        </div>
        <template v-else>
          <div class="app-files__meta">
            <span>{{ sizeText(file.size) }}</span>
            <span v-if="file.binary">二进制文件,不显示内容</span>
            <span v-else-if="file.truncated">只显示前 200KB</span>
            <button type="button" class="app-files__copy" title="复制相对路径" @click="copyPath">复制路径</button>
          </div>
          <pre v-if="!file.binary" class="app-files__code"><code><span v-for="(line, index) in lines" :key="index" class="app-files__line"><span class="app-files__ln">{{ index + 1 }}</span>{{ line }}
</span></code></pre>
        </template>
      </section>
    </div>
  </div>
</template>

<style scoped lang="scss">
.app-files {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  background: var(--bg-elevated, #ffffff);
}

.app-files__head {
  flex: none;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 9px 12px;
  border-bottom: 1px solid var(--ai-border-2, rgba(30, 64, 175, 0.12));
}

.app-files__title { font-size: 12px; font-weight: 600; color: var(--ai-text, #0f172a); }

.app-files__path {
  flex: 1;
  min-width: 0;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 11px;
  color: var(--ai-text2, #475569);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.app-files__ghost {
  flex: none;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 24px;
  padding: 0 8px;
  border: 1px solid var(--ai-border-2, rgba(30, 64, 175, 0.12));
  border-radius: 999px;
  background: transparent;
  font-size: 11px;
  color: var(--ai-text2, #475569);
  cursor: pointer;
  transition: background-color 140ms var(--ease-out, ease-out), color 140ms var(--ease-out, ease-out);

  svg { width: 12px; height: 12px; }
  &:hover:not(:disabled) { background: var(--ai-hover, rgba(37, 99, 235, 0.06)); color: var(--accent, #2563eb); }

  &--right { margin-left: auto; padding: 0; width: 24px; justify-content: center; }
}

.app-files__body { flex: 1; min-height: 0; display: flex; }

.app-files__tree {
  flex: none;
  width: 190px;
  padding: 6px 4px;
  overflow: auto;
  border-right: 1px solid var(--ai-border-2, rgba(30, 64, 175, 0.12));
  background: var(--ai-card-off, #f7faff);
}

.app-files__item {
  display: flex;
  align-items: center;
  gap: 2px;
  width: 100%;
  height: 24px;
  padding-right: 6px;
  border: none;
  border-radius: 6px;
  background: transparent;
  font-size: 11.5px;
  color: var(--ai-text2, #475569);
  text-align: left;
  cursor: pointer;

  &:hover { background: var(--ai-hover, rgba(37, 99, 235, 0.06)); }
  &.is-on { background: var(--accent-weak, rgba(37, 99, 235, 0.12)); color: var(--accent, #2563eb); }
  &.is-dir { color: var(--ai-text, #0f172a); font-weight: 500; }
}

.app-files__caret {
  flex: none;
  width: 12px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  color: var(--ai-text3, #94a3b8);

  svg {
    width: 10px;
    height: 10px;
    transition: transform 140ms var(--ease-out, ease-out);

    &.is-collapsed { transform: rotate(-90deg); }
  }
}

.app-files__name {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 11px;
}

.app-files__view { flex: 1; min-width: 0; min-height: 0; display: flex; flex-direction: column; }

.app-files__meta {
  flex: none;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 6px 10px;
  border-bottom: 1px solid var(--ai-border-1, rgba(30, 64, 175, 0.06));
  font-size: 10.5px;
  color: var(--ai-text3, #94a3b8);
}

.app-files__copy {
  margin-left: auto;
  height: 22px;
  padding: 0 8px;
  border: 1px solid var(--ai-border-2, rgba(30, 64, 175, 0.12));
  border-radius: 999px;
  background: transparent;
  font-size: 10.5px;
  color: var(--ai-text2, #475569);
  cursor: pointer;

  &:hover { border-color: var(--accent-border, rgba(37, 99, 235, 0.28)); color: var(--accent, #2563eb); }
}

.app-files__code {
  flex: 1;
  min-height: 0;
  margin: 0;
  padding: 8px 0 16px;
  overflow: auto;
  background: var(--ai-code-bg, #f8fafc);
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 11px;
  line-height: 1.65;
  color: var(--ai-text, #0f172a);
  tab-size: 2;
}

.app-files__line {
  display: block;
  padding-right: 12px;
  white-space: pre;

  &:hover { background: var(--ai-hover, rgba(37, 99, 235, 0.05)); }
}

.app-files__ln {
  display: inline-block;
  width: 34px;
  padding-right: 10px;
  margin-right: 8px;
  text-align: right;
  color: var(--ai-text3, #94a3b8);
  user-select: none;
  border-right: 1px solid var(--ai-border-1, rgba(30, 64, 175, 0.06));
}

.app-files__hint {
  padding: 14px 12px;
  font-size: 11.5px;
  color: var(--ai-text3, #94a3b8);

  &--error { color: var(--danger-text, #b91c1c); }
  &--dim { font-size: 10.5px; line-height: 1.7; }
}

.app-files__empty {
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 6px;
  padding: 24px;
  text-align: center;
  font-size: 11.5px;
  color: var(--ai-text3, #94a3b8);

  p { margin: 0; }
}

/* 窄面板:树和内容互相切换,一次只占满一栏 */
@container (max-width: 520px) {
  .app-files__tree { width: 150px; }

  .app-files.is-viewing .app-files__tree { display: none; }

  .app-files:not(.is-viewing) .app-files__view { display: none; }
}

@container (max-width: 400px) {
  .app-files__tree { width: 132px; }
}

.is-spinning { animation: app-files-spin 0.9s linear infinite; }

@keyframes app-files-spin {
  to { transform: rotate(360deg); }
}
</style>
