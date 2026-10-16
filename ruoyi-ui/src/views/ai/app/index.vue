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
        <el-table-column label="发布" min-width="220" show-overflow-tooltip>
          <template #default="{ row }">
            <template v-if="row.publish && row.publish.status === 'SUCCEEDED'">
              <a class="publish-link" :href="row.publish.entryUrl" target="_blank" rel="noopener">{{ row.publish.domain }}</a>
              <el-tag v-if="row.publish.verifyStatus === 'FAILED'" size="small" type="warning" class="publish-tag">待生效</el-tag>
            </template>
            <span v-else class="bind-text">未发布</span>
          </template>
        </el-table-column>
        <el-table-column label="创建时间" width="170" align="center">
          <template #default="{ row }">
            <span class="time-cell">{{ parseTime(row.createTime) || '—' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="200" align="center" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" icon="View" @click="handlePreview(row)" v-hasPermi="['ai:app:query']">预览</el-button>
            <el-button link type="primary" icon="Promotion" @click="handlePublishDialog(row)" v-hasPermi="['ai:app:query']">发布</el-button>
          </template>
        </el-table-column>
      </el-table>
    </div>

    <div v-show="total > 0" class="app-pagination">
      <pagination :total="total" v-model:page="queryParams.pageNum" v-model:limit="queryParams.pageSize" @pagination="getList" />
    </div>

    <!-- 发布:填域名前缀 → 平台补固定后缀;已发布则显示地址与探测结论,可下线 -->
    <el-dialog
      v-model="publishVisible"
      :title="'发布应用 · ' + (publishTarget?.appName || '')"
      width="540px"
      append-to-body
      @closed="handlePublishClosed"
    >
      <div class="publish-body" v-loading="publishLoading">
        <div class="publish-field">
          <span class="publish-label">域名前缀</span>
          <div class="publish-input">
            <el-input
              v-model="publishForm.domain"
              placeholder="my-notes"
              maxlength="40"
              :disabled="publishing"
              @keyup.enter="handlePublish"
            />
            <span class="publish-suffix">.{{ publishSuffix }}</span>
          </div>
        </div>
        <p class="publish-tip">
          只能用英文小写字母、数字和连字符(不能有中文、下划线或空格),长度 3~40;
          <template v-if="publishForm.domain">发布后访问 <b>https://{{ publishForm.domain }}.{{ publishSuffix }}/</b></template>
          <template v-else>例如 my-notes</template>
        </p>
        <p class="publish-tip publish-tip--warn">
          发布的是当前构建产物(app/dist):代码改过后要先让智能体执行 <code>sh check.sh build</code>,再点一次发布覆盖线上内容。
        </p>

        <div v-if="publishRecord" class="publish-card">
          <div class="publish-card__row">
            <span class="publish-card__url">{{ publishRecord.entryUrl }}</span>
            <button type="button" class="apple-btn apple-btn--ghost" @click="copyUrl(publishRecord.entryUrl)">复制</button>
            <a class="apple-btn apple-btn--ghost" :href="publishRecord.entryUrl" target="_blank" rel="noopener">打开</a>
          </div>
          <div class="publish-card__meta">
            版本 {{ publishRecord.appVersion || '—' }} · {{ publishRecord.fileCount || 0 }} 个文件 ·
            {{ formatBytes(publishRecord.totalBytes) }} ·
            {{ parseTime(publishRecord.publishTime) || '—' }}
          </div>
          <div v-if="publishRecord.verifyStatus === 'OK'" class="publish-card__ok">网关探测正常,域名已可直接访问</div>
          <div v-else-if="publishRecord.verifyStatus === 'FAILED'" class="publish-card__warn">{{ publishRecord.message }}</div>
        </div>
      </div>
      <template #footer>
        <el-button v-if="publishRecord" type="danger" plain :loading="unpublishing" @click="handleUnpublish">下线</el-button>
        <el-button @click="publishVisible = false">关闭</el-button>
        <el-button type="primary" :loading="publishing" @click="handlePublish">发布</el-button>
      </template>
    </el-dialog>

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
import { listApp, openApp, getAppPublish, publishApp, unpublishApp } from '@/api/ai/app'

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

// ---------- 发布 ----------
const publishVisible = ref(false)
const publishLoading = ref(false)
const publishing = ref(false)
const unpublishing = ref(false)
const publishTarget = ref(null)
const publishRecord = ref(null)
const publishSuffix = ref('')
const publishForm = reactive({ domain: '' })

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

// ---------- 发布 ----------

/** 打开发布弹窗:拉一次发布状态,顺带拿到服务端配置的域名后缀(前端不硬编码) */
function handlePublishDialog(row) {
  publishTarget.value = row
  publishRecord.value = row.publish || null
  publishForm.domain = row.publish?.subdomain || ''
  publishVisible.value = true
  publishLoading.value = true
  getAppPublish(row.appId).then(res => {
    publishRecord.value = res.data || null
    if (res.publishSuffix) publishSuffix.value = res.publishSuffix
    if (!publishForm.domain && publishRecord.value?.subdomain) {
      publishForm.domain = publishRecord.value.subdomain
    }
  }).catch(() => {}).finally(() => { publishLoading.value = false })
}

function handlePublishClosed() {
  publishTarget.value = null
  publishRecord.value = null
  publishForm.domain = ''
  getList()
}

function handlePublish() {
  const appId = publishTarget.value?.appId
  if (!appId) return
  const domain = (publishForm.domain || '').trim()
  if (!domain) {
    proxy.$modal.msgWarning('请填写域名前缀(例如 my-notes)')
    return
  }
  publishing.value = true
  publishApp(appId, domain).then(res => {
    publishRecord.value = res.data || null
    proxy.$modal.msgSuccess('已发布:' + (publishRecord.value?.entryUrl || ''))
    if (publishRecord.value?.verifyStatus === 'FAILED') {
      proxy.$modal.msgWarning(publishRecord.value.message || '已发布,但网关探测未通过')
    }
    getList()
  }).catch(e => {
    proxy.$modal.msgError(e?.msg || '发布失败')
  }).finally(() => { publishing.value = false })
}

function handleUnpublish() {
  const appId = publishTarget.value?.appId
  if (!appId) return
  proxy.$modal.confirm('下线后该域名立即不可访问,且域名会释放给其他应用使用。确定下线?').then(() => {
    unpublishing.value = true
    return unpublishApp(appId).then(res => {
      proxy.$modal.msgSuccess('已下线:' + (res.data?.domain || ''))
      publishRecord.value = null
      publishForm.domain = ''
      getList()
    })
  }).catch(() => {}).finally(() => { unpublishing.value = false })
}

function copyUrl(url) {
  if (!url) return
  const done = () => proxy.$modal.msgSuccess('已复制:' + url)
  if (navigator.clipboard?.writeText) {
    navigator.clipboard.writeText(url).then(done).catch(() => fallbackCopy(url, done))
    return
  }
  fallbackCopy(url, done)
}

function fallbackCopy(text, done) {
  const input = document.createElement('textarea')
  input.value = text
  input.style.position = 'fixed'
  input.style.opacity = '0'
  document.body.appendChild(input)
  input.select()
  try {
    document.execCommand('copy')
    done()
  } catch (e) {
    proxy.$modal.msgWarning('复制失败,请手动选中复制')
  }
  document.body.removeChild(input)
}

function formatBytes(bytes) {
  const value = Number(bytes || 0)
  if (value < 1024) return value + ' B'
  if (value < 1024 * 1024) return (value / 1024).toFixed(1) + ' KB'
  return (value / 1024 / 1024).toFixed(1) + ' MB'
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

/* ---------- 发布 ---------- */
.publish-link { color: $blue; text-decoration: none; font-size: 13px; &:hover { text-decoration: underline; } }
.publish-tag { margin-left: 6px; }

.publish-body { display: flex; flex-direction: column; gap: 10px; }
.publish-field { display: flex; align-items: center; gap: 10px; }
.publish-label { flex: none; width: 68px; font-size: 13px; color: $text2; }
.publish-input { flex: 1; display: flex; align-items: center; gap: 6px; min-width: 0; }
.publish-suffix { flex: none; font-family: $mono; font-size: 12.5px; color: $text2; }
.publish-tip { margin: 0; font-size: 12px; line-height: 1.7; color: $gray;
  code { font-family: $mono; background: var(--ai-fill-2); padding: 0 4px; border-radius: 4px; }
  b { color: $text; }
}
.publish-tip--warn { color: $text2; }

.publish-card {
  margin-top: 4px; padding: 12px 14px; border-radius: 12px;
  background: var(--ai-fill-1); border: 1px solid var(--ai-border);
  display: flex; flex-direction: column; gap: 6px;
  &__row { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
  &__url { font-family: $mono; font-size: 13px; color: $text; word-break: break-all; }
  &__meta { font-size: 12px; color: $gray; }
  &__ok { font-size: 12px; color: #0f7b3f; }
  &__warn { font-size: 12px; color: #b45309; line-height: 1.7; }
}
</style>
