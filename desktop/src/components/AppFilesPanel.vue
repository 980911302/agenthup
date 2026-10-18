<script setup>
import { computed, ref, watch } from 'vue'
import hljs from 'highlight.js/lib/core'
import javascript from 'highlight.js/lib/languages/javascript'
import typescript from 'highlight.js/lib/languages/typescript'
import json from 'highlight.js/lib/languages/json'
import xml from 'highlight.js/lib/languages/xml'
import cssLang from 'highlight.js/lib/languages/css'
import scssLang from 'highlight.js/lib/languages/scss'
import lessLang from 'highlight.js/lib/languages/less'
import markdown from 'highlight.js/lib/languages/markdown'
import bash from 'highlight.js/lib/languages/bash'
import yaml from 'highlight.js/lib/languages/yaml'
import ini from 'highlight.js/lib/languages/ini'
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

/** 文件名过滤。空串时不过滤,避免每次输入都重建整棵树 */
const keyword = ref('')

/**
 * 搜索命中的项 —— 连同它的各级父目录一起留下,否则匹配到 src/lib/a.ts 时
 * 树上只剩一个孤零零的叶子,看不出它在哪一层。
 */
const searchedEntries = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  if (!kw) return visibleEntries.value
  const keep = new Set()
  for (const item of entries.value) {
    if (!item.path.toLowerCase().includes(kw)) continue
    keep.add(item.path)
    const parts = item.path.split('/')
    for (let i = 1; i < parts.length; i++) keep.add(parts.slice(0, i).join('/'))
  }
  return entries.value.filter(item => keep.has(item.path))
})

/**
 * 文件类型角标:扩展名 → {文字, 色}。
 *
 * <p>不引图标库 —— 一个两三字符的彩色角标就够区分类型了,而图标库为了几十个
 * 文件类型要拖进来一整套 SVG。颜色沿用各语言社区的习惯色(ts 蓝、js 黄、vue 绿…),
 * 扫一眼就能定位,这正是原先纯文本列表最缺的。
 */
const FILE_BADGES = {
  ts: ['TS', '#2f74c0'], tsx: ['TS', '#2f74c0'], mts: ['TS', '#2f74c0'],
  js: ['JS', '#c9a227'], jsx: ['JS', '#c9a227'], mjs: ['JS', '#c9a227'], cjs: ['JS', '#c9a227'],
  vue: ['V', '#41b883'],
  json: ['{}', '#d98b2b'], jsonc: ['{}', '#d98b2b'],
  html: ['<>', '#e3643b'], htm: ['<>', '#e3643b'],
  css: ['#', '#6e5bd6'], scss: ['#', '#c6538c'], sass: ['#', '#c6538c'], less: ['#', '#2b5e8f'],
  md: ['M', '#3b7dd8'], mdx: ['M', '#3b7dd8'],
  sh: ['$', '#4f8a5b'], bash: ['$', '#4f8a5b'],
  yml: ['Y', '#8a5bd6'], yaml: ['Y', '#8a5bd6'],
  svg: ['◆', '#d9892b'], png: ['◆', '#8a8f98'], jpg: ['◆', '#8a8f98'], jpeg: ['◆', '#8a8f98'],
  webp: ['◆', '#8a8f98'], gif: ['◆', '#8a8f98'], ico: ['◆', '#8a8f98'],
  toml: ['T', '#8a6d3b'], env: ['E', '#7a8a3b'], sql: ['S', '#3b8a8a'], txt: ['T', '#8a8f98']
}

function badgeOf(name) {
  const ext = (name.split('.').pop() || '').toLowerCase()
  return FILE_BADGES[ext] || ['·', '#9aa3af']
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
    // 默认全折叠:源码树动辄几十个文件,全展开一屏滚不完,要找的东西反而被淹掉。
    // 搜索那条路不受影响 —— searchedEntries 直接按 entries 过滤,不看 collapsed。
    collapsed.value = new Set(entries.value.filter(item => item.dir).map(item => item.path))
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

/*
 * 按需注册语言,不引 highlight.js 整包 —— 整包带 190+ 种语言,而应用模版里只会出现
 * 这十来种。core + 这些约 30KB gzip。
 */
for (const [name, lang] of Object.entries({
  javascript, typescript, json, xml, css: cssLang, scss: scssLang, less: lessLang,
  markdown, bash, yaml, ini
})) {
  hljs.registerLanguage(name, lang)
}

/** 扩展名 → hljs 语言。vue/svg 走 xml(SFC 的模板部分最接近),.env 走 ini */
const LANG_BY_EXT = {
  ts: 'typescript', tsx: 'typescript', mts: 'typescript', cts: 'typescript',
  js: 'javascript', jsx: 'javascript', mjs: 'javascript', cjs: 'javascript',
  json: 'json', jsonc: 'json',
  html: 'xml', htm: 'xml', vue: 'xml', svg: 'xml', xml: 'xml',
  css: 'css', scss: 'scss', sass: 'scss', less: 'less',
  md: 'markdown', mdx: 'markdown',
  sh: 'bash', bash: 'bash', zsh: 'bash',
  yml: 'yaml', yaml: 'yaml',
  env: 'ini', toml: 'ini', ini: 'ini'
}

function escapeHtml(text) {
  return text.replace(/[&<>]/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;' }[c]))
}

/**
 * 整个文件一次性高亮,<b>不逐行</b>:块注释、模板字符串、JSX 都是跨行结构,
 * 按行分别高亮会在每行边界断开,文件头那段 \/** *\/ 注释会花掉一大片。
 *
 * <p>行号因此不能再插在每行开头(那要拆 HTML,一拆 span 配对就坏),改成左边独立一列,
 * 靠两列共享同一个 line-height 对齐。
 *
 * <p>v-html 的安全性:hljs 会转义原文再加标签,认不出语言时走 escapeHtml 兜底。
 */
const highlightedHtml = computed(() => {
  const text = file.value?.text
  if (!text || file.value?.binary) return ''
  const ext = (currentPath.value.split('.').pop() || '').toLowerCase()
  const lang = LANG_BY_EXT[ext]
  if (!lang) return escapeHtml(text)
  try {
    return hljs.highlight(text, { language: lang, ignoreIllegals: true }).value
  } catch (_) {
    return escapeHtml(text)
  }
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
      <!--
        「返回」只在窄面板有意义 —— 宽面板下左树和右内容并排,树一直在,点返回什么都不会变
        (看着就像按钮坏了)。两个都渲染、由容器查询决定显示哪个,而不是用 showContent
        在模板里二选一:宽窄是布局问题,不是状态问题。
      -->
      <button type="button" class="app-files__ghost app-files__back" title="返回文件列表" @click="backToTree">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
          <path d="M15 5l-7 7 7 7"/>
        </svg>
        <span>文件</span>
      </button>
      <span class="app-files__title">文件</span>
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
        <div v-if="entries.length" class="app-files__search">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
            <circle cx="11" cy="11" r="7"/><path d="M20 20l-3.5-3.5"/>
          </svg>
          <input v-model="keyword" type="search" placeholder="搜索文件" aria-label="搜索文件" />
        </div>
        <div v-if="loading && !entries.length" class="app-files__hint">正在读取…</div>
        <div v-else-if="errorText" class="app-files__hint app-files__hint--error">{{ errorText }}</div>
        <div v-else-if="!entries.length" class="app-files__hint">还没有源码</div>
        <template v-else>
          <button
            v-for="item in searchedEntries"
            :key="item.path"
            type="button"
            class="app-files__item"
            :class="{ 'is-on': item.path === currentPath, 'is-dir': item.dir }"
            :style="{ paddingLeft: 8 + depthOf(item.path) * 12 + 'px' }"
            :title="item.path"
            @click="openFile(item)"
          >
            <span class="app-files__caret" aria-hidden="true">
              <svg v-if="item.dir" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" :class="{ 'is-collapsed': collapsed.has(item.path) }">
                <path d="M6 9l6 6 6-6"/>
              </svg>
            </span>
            <!-- 目录不画角标,但位置要留 —— 不留的话同层的文件名会比目录名右移一个角标宽,
                 整棵树看着就是歪的(目录另有左边的展开箭头可区分) -->
            <span
              class="app-files__badge"
              :style="item.dir ? null : { color: badgeOf(item.name)[1] }"
              aria-hidden="true"
            >{{ item.dir ? '' : badgeOf(item.name)[0] }}</span>
            <span class="app-files__name">{{ item.name }}</span>
          </button>
          <p v-if="keyword.trim() && !searchedEntries.length" class="app-files__hint app-files__hint--dim">没有匹配「{{ keyword }}」的文件</p>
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
          <div v-if="!file.binary" class="app-files__code">
            <div class="app-files__gutter" aria-hidden="true"><span v-for="n in lines.length" :key="n">{{ n }}</span></div>
            <pre class="app-files__pre"><code class="hljs" v-html="highlightedHtml"></code></pre>
          </div>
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
  /* 左右 16px 与预览面板顶栏(padding: 12px 16px)对齐 —— 顶栏标题、这里的「文件」
     和下面树里的首层图标要落在同一条竖线上,否则三层各缩进一点,看着就是没对齐 */
  padding: 9px 16px;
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
  padding: 6px 8px;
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

/*
 * 代码区:左行号列 + 右高亮列。
 *
 * 行号没法再插在每行开头 —— 高亮是整个文件一次性做的(跨行的块注释、模板字符串
 * 不能按行切),拆 HTML 会破坏 span 配对。两列靠共享同一个 line-height 对齐,
 * 所以这两个值必须跟着一起改。
 */
.app-files__code {
  flex: 1;
  min-height: 0;
  margin: 0;
  display: flex;
  align-items: flex-start;
  overflow: auto;
  background: var(--ai-code-bg, #f8fafc);
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 11px;
  line-height: 1.65;
  color: var(--ai-text, #0f172a);
  tab-size: 2;

  /* 亮色配色(GitHub 口径);暗色在文件末尾整体覆盖 */
  --hl-keyword: #cf222e;
  --hl-string: #0a3069;
  --hl-comment: #6e7781;
  --hl-number: #0550ae;
  --hl-title: #8250df;
  --hl-tag: #116329;
  --hl-attr: #0550ae;
  --hl-meta: #6e7781;
}

.app-files__gutter {
  position: sticky;
  left: 0;
  z-index: 1;
  flex: none;
  display: flex;
  flex-direction: column;
  padding: 8px 10px 16px 12px;
  text-align: right;
  color: var(--ai-text3, #94a3b8);
  background: var(--ai-code-bg, #f8fafc);
  border-right: 1px solid var(--ai-border-1, rgba(30, 64, 175, 0.06));
  user-select: none;

  span { display: block; }
}

.app-files__pre {
  flex: 1;
  min-width: 0;
  margin: 0;
  padding: 8px 14px 16px;
  /* 滚动交给外层两列容器,否则行号列会跟代码分别滚 */
  overflow: visible;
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

/*
 * 宽面板:树常驻,没有「返回」可言 —— 标题用纯文字,左端才能和预览面板顶栏
 * (padding-left 16px 的纯文字标题)落在同一条竖线上;pill 按钮自带内边距会把文字推右。
 */
.app-files__back { display: none; }

/* 窄面板:树和内容互相切换,一次只占满一栏 */
@container (max-width: 520px) {
  .app-files__tree { width: 150px; }

  .app-files.is-viewing .app-files__tree { display: none; }

  .app-files:not(.is-viewing) .app-files__view { display: none; }

  /* 这时树被藏了,「返回」才真的能把它换回来 */
  .app-files.is-viewing .app-files__back { display: inline-flex; }

  .app-files.is-viewing .app-files__title { display: none; }
}

@container (max-width: 400px) {
  .app-files__tree { width: 132px; }
}

.is-spinning { animation: app-files-spin 0.9s linear infinite; }

@keyframes app-files-spin {
  to { transform: rotate(360deg); }
}

/* 搜索框:贴在树顶部,跟着树一起滚出视野会找不到,所以 sticky */
.app-files__search {
  position: sticky;
  top: -6px;
  z-index: 2;
  display: flex;
  align-items: center;
  gap: 6px;
  margin: -6px -8px 6px;
  /*
   * 左 16px 不是随手取的:负 margin 把这一条拉到树容器的左边缘(抵消 tree 的 8px),
   * 所以这里的 padding-left 就是它相对面板左边界的位置,要和头部「文件」(head 的
   * padding-left: 16px)、列表项(tree 8px + item 8px)落在同一条竖线上。
   * 原先写 10px,放大镜就比上面的标题矮了 6px。
   */
  padding: 8px 12px 8px 16px;
  background: var(--bg-elevated, #ffffff);
  border-bottom: 1px solid var(--divider, #e2e8f0);
  color: var(--text-tertiary, #94a3b8);

  svg { width: 14px; height: 14px; flex: none; }

  input {
    flex: 1;
    min-width: 0;
    border: none;
    outline: none;
    background: transparent;
    font-size: 12px;
    color: var(--text, #0f172a);

    &::placeholder { color: var(--text-tertiary, #94a3b8); }
    /* Safari 的搜索框自带清除按钮,和这里的留白打架 */
    &::-webkit-search-decoration { -webkit-appearance: none; }
  }
}

/*
 * 文件类型角标。原先列表只有文件名,一屏二三十个等宽字串,找一个 .ts 要逐行读;
 * 两三个字符的彩色标记让类型变成可扫描的视觉特征,这是对比图里差距最大的一项。
 */
.app-files__badge {
  flex: none;
  width: 18px;
  font-size: 10px;
  font-weight: 700;
  line-height: 1;
  text-align: center;
  letter-spacing: -0.3px;
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
}

/*
 * hljs 配色。不引它自带的主题文件:那要亮/暗各一份、同时引会互相覆盖,
 * 而本应用用 [data-theme="dark"] 切换。这里只映射到 CSS 变量,暗色下换一组值即可。
 *
 * :deep() 不能省 —— v-html 插入的节点不带 scoped 属性,不穿透的话这些规则一条都不生效。
 */
:deep(.hljs-keyword),
:deep(.hljs-built_in),
:deep(.hljs-type),
:deep(.hljs-selector-tag) { color: var(--hl-keyword); }

:deep(.hljs-string),
:deep(.hljs-regexp),
:deep(.hljs-template-variable) { color: var(--hl-string); }

:deep(.hljs-comment),
:deep(.hljs-quote) { color: var(--hl-comment); font-style: italic; }

:deep(.hljs-number),
:deep(.hljs-literal),
:deep(.hljs-symbol) { color: var(--hl-number); }

:deep(.hljs-title),
:deep(.hljs-function),
:deep(.hljs-title.class_),
:deep(.hljs-title.function_) { color: var(--hl-title); }

:deep(.hljs-tag),
:deep(.hljs-name),
:deep(.hljs-selector-class),
:deep(.hljs-selector-id) { color: var(--hl-tag); }

:deep(.hljs-attr),
:deep(.hljs-attribute),
:deep(.hljs-property),
:deep(.hljs-variable) { color: var(--hl-attr); }

:deep(.hljs-meta),
:deep(.hljs-doctag),
:deep(.hljs-params) { color: var(--hl-meta); }

[data-theme="dark"] .app-files__code {
  --hl-keyword: #ff7b72;
  --hl-string: #a5d6ff;
  --hl-comment: #8b949e;
  --hl-number: #79c0ff;
  --hl-title: #d2a8ff;
  --hl-tag: #7ee787;
  --hl-attr: #79c0ff;
  --hl-meta: #8b949e;
}
</style>
