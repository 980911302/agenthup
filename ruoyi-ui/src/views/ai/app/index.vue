<template>
  <div class="app-page">
    <header class="app-header">
      <div class="app-header__left">
        <h1 class="app-header__title">我的应用</h1>
        <span class="app-header__count">{{ total }} 个</span>
      </div>
    </header>

    <div class="app-search">
      <div class="app-search__field">
        <svg class="app-search__icon" width="15" height="15" viewBox="0 0 15 15" fill="none">
          <circle cx="6.5" cy="6.5" r="5.5" stroke="currentColor" stroke-width="1.4"/>
          <path d="M10.5 10.5L14 14" stroke="currentColor" stroke-width="1.4" stroke-linecap="round"/>
        </svg>
        <input v-model="queryParams.appName" class="app-search__input" placeholder="搜索应用名称…" @keyup.enter="handleQuery" />
        <button type="button" v-if="queryParams.appName" class="app-search__clear" @click="queryParams.appName = ''; handleQuery()">✕</button>
      </div>
      <button type="button" class="apple-btn apple-btn--ghost" @click="resetQuery">重置</button>
    </div>

    <div class="app-table-wrap" v-loading="loading">
      <el-table :data="appList" class="app-table" empty-text="还没有应用:在对话里让搭建智能体开发一个,创建后这里会出现">
        <el-table-column label="名称" min-width="200" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="app-name-cell">{{ row.appName }}</span>
          </template>
        </el-table-column>
        <el-table-column label="应用 ID" width="100" align="center">
          <template #default="{ row }">
            <span class="mono-text">{{ row.appId }}</span>
          </template>
        </el-table-column>
        <el-table-column label="模版" width="200">
          <template #default="{ row }">
            <span class="mono-text">{{ row.templateCode }}@{{ row.templateVersion }}</span>
          </template>
        </el-table-column>
        <el-table-column label="绑定" width="200" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="bind-text">{{ row.projectId ? '项目 #' + row.projectId : '会话 ' + row.sessionId }}</span>
          </template>
        </el-table-column>
        <el-table-column label="创建时间" width="170" align="center">
          <template #default="{ row }">
            <span class="time-cell">{{ parseTime(row.createTime) || '—' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="140" align="center" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" icon="View" @click="handlePreview(row)" v-hasPermi="['ai:app:query']">预览</el-button>
          </template>
        </el-table-column>
      </el-table>
    </div>

    <div v-show="total > 0" class="app-pagination">
      <pagination :total="total" v-model:page="queryParams.pageNum" v-model:limit="queryParams.pageSize" @pagination="getList" />
    </div>

    <!-- 预览:iframe + 宿主握手(向应用注入数据令牌/数据面地址/schema) -->
    <el-dialog
      v-model="previewVisible"
      :title="previewTitle"
      width="86%"
      top="4vh"
      destroy-on-close
      append-to-body
      class="app-preview-dialog"
      @closed="handlePreviewClosed"
    >
      <div class="preview-toolbar">
        <span class="preview-hint">预览是构建产物(app/dist)的只读快照:代码改过后要让智能体重新执行 sh check.sh build 再刷新</span>
        <button type="button" class="apple-btn apple-btn--ghost" @click="reloadPreview">刷新</button>
      </div>
      <div class="preview-frame-wrap" v-loading="previewLoading">
        <iframe
          v-if="previewSrc"
          ref="previewFrame"
          :key="previewKey"
          :src="previewSrc"
          class="preview-frame"
          sandbox="allow-scripts allow-forms allow-popups allow-downloads"
          referrerpolicy="no-referrer"
          @load="previewLoading = false"
        />
        <div v-else class="preview-empty">{{ previewError || '正在准备预览…' }}</div>
      </div>
    </el-dialog>
  </div>
</template>

<script setup name="AiApp">
import { listApp, openApp } from '@/api/ai/app'

const { proxy } = getCurrentInstance()

const appList = ref([])
const loading = ref(true)
const total = ref(0)

const previewVisible = ref(false)
const previewLoading = ref(false)
const previewSrc = ref('')
const previewKey = ref(0)
const previewTitle = ref('')
const previewError = ref('')
const previewFrame = ref(null)
const openResult = ref(null)

const data = reactive({
  queryParams: {
    pageNum: 1,
    pageSize: 10,
    appName: undefined
  }
})
const { queryParams } = toRefs(data)

function getList() {
  loading.value = true
  listApp(queryParams.value).then(res => {
    appList.value = res.rows || []
    total.value = res.total || 0
  }).finally(() => { loading.value = false })
}

function handleQuery() {
  queryParams.value.pageNum = 1
  getList()
}

function resetQuery() {
  queryParams.value = { pageNum: 1, pageSize: queryParams.value.pageSize, appName: undefined }
  getList()
}

function apiBase() {
  return import.meta.env.VITE_APP_BASE_API || ''
}

function handlePreview(row) {
  previewTitle.value = row.appName || ('应用 #' + row.appId)
  previewVisible.value = true
  previewLoading.value = true
  previewError.value = ''
  previewSrc.value = ''
  openResult.value = null
  openApp(row.appId).then(res => {
    openResult.value = res.data || null
    if (!openResult.value) {
      previewError.value = '打开失败'
      previewLoading.value = false
      return
    }
    previewSrc.value = apiBase() + openResult.value.entryPath + '?t=' + Date.now()
    previewKey.value++
  }).catch(e => {
    previewError.value = e?.msg || '打开失败'
    previewLoading.value = false
  })
}

function reloadPreview() {
  if (!previewSrc.value) return
  previewLoading.value = true
  const base = previewSrc.value.split('?')[0]
  previewSrc.value = base + '?t=' + Date.now()
  previewKey.value++
}

function handlePreviewClosed() {
  previewSrc.value = ''
  previewError.value = ''
  openResult.value = null
}

/** 应用发起握手(agenthub-app:hello)后,把数据上下文注入回去;必须校验消息来自预览 iframe */
function onHostMessage(event) {
  const frame = previewFrame.value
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

onMounted(() => {
  window.addEventListener('message', onHostMessage)
})

onBeforeUnmount(() => {
  window.removeEventListener('message', onHostMessage)
})

getList()
</script>

<style scoped lang="scss">
@use '../../../assets/styles/ai-tokens.scss' as *;

.app-page {
  font-family: $font; padding: 40px 48px; min-height: calc(100vh - 84px); -webkit-font-smoothing: antialiased;
  background: var(--ai-page-bg);
  @media (max-width: 768px) { padding: 24px 16px; }
}

.app-header {
  display: flex; align-items: baseline; justify-content: space-between; margin-bottom: 28px;
  &__left { display: flex; align-items: baseline; gap: 12px; }
  &__title { font-size: 34px; font-weight: 700; color: $text; letter-spacing: -0.4px; margin: 0; }
  &__count { font-size: 15px; color: $gray; }
}

.apple-btn {
  display: inline-flex; align-items: center; gap: 6px; font-family: $font; font-size: 14px; font-weight: 500;
  border: none; border-radius: 980px; padding: 8px 18px; cursor: pointer; transition: all 0.2s $ease; outline: none;
  &:active { transform: scale(0.96); }
  &--ghost { background: transparent; color: $blue; padding: 10px 16px; &:hover { background: rgba(10,132,255,0.08); } }
}

.app-search {
  display: flex; align-items: center; gap: 10px; margin-bottom: 20px; flex-wrap: wrap;
  &__field { position: relative; flex: 1; min-width: 220px; max-width: 320px; }
  &__icon { position: absolute; left: 13px; top: 50%; transform: translateY(-50%); color: $gray2; pointer-events: none; }
  &__input {
    width: 100%; height: 38px; padding: 0 32px 0 36px; border: none; border-radius: 980px;
    background: var(--ai-search-bg); font-size: 14px; font-family: $font; color: $text; outline: none;
    transition: all 0.25s $ease; box-shadow: 0 1px 3px var(--ai-border);
    &::placeholder { color: $gray2; }
    &:focus { background: var(--ai-card-bg); box-shadow: 0 0 0 4px rgba(10,132,255,0.12), 0 2px 12px var(--ai-border-2); }
  }
  &__clear {
    position: absolute; right: 10px; top: 50%; transform: translateY(-50%); width: 18px; height: 18px;
    border: none; border-radius: 50%; background: $gray3; color: #fff; font-size: 9px; cursor: pointer;
    display: flex; align-items: center; justify-content: center; &:hover { background: $gray; }
  }
}

.app-table-wrap {
  background: var(--ai-card-bg); border: 1px solid var(--ai-border); border-radius: 16px;
  box-shadow: 0 1px 2px var(--ai-fill-2); overflow: hidden; padding: 4px 0;
}
.app-table {
  :deep(.el-table__header th) {
    background: transparent; color: $gray; font-weight: 600; font-size: 12px;
  }
  :deep(.el-table__row td) { border-color: var(--ai-fill-2); }
}
.app-pagination { margin-top: 24px; display: flex; justify-content: center; }

.app-name-cell { font-weight: 500; color: $text; }
.mono-text { font-family: $mono; font-size: 12.5px; color: $text2; }
.bind-text { font-size: 12.5px; color: $text2; }
.time-cell { font-size: 12px; color: $text2; font-variant-numeric: tabular-nums; }

.preview-toolbar {
  display: flex; align-items: center; justify-content: space-between; gap: 12px; margin-bottom: 10px;
}
.preview-hint { font-size: 12px; color: $gray; }
.preview-frame-wrap {
  position: relative; height: min(74vh, 820px); border-radius: 12px; overflow: hidden;
  background: var(--ai-fill-1); border: 1px solid var(--ai-border);
}
.preview-frame { width: 100%; height: 100%; border: none; background: #fff; }
.preview-empty {
  height: 100%; display: flex; align-items: center; justify-content: center;
  font-size: 13px; color: $gray; padding: 24px; text-align: center; line-height: 1.8;
}
</style>
