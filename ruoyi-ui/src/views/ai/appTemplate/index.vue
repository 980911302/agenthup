<template>
  <div class="tpl-page">
    <header class="tpl-header">
      <div class="tpl-header__left">
        <h1 class="tpl-header__title">应用模版</h1>
        <span class="tpl-header__count">{{ total }} 个</span>
      </div>
      <div class="tpl-header__actions">
        <button type="button" class="apple-btn apple-btn--add" @click="handleAdd" v-hasPermi="['ai:appTemplate:add']">
          <svg width="14" height="14" viewBox="0 0 14 14" fill="none"><path d="M7 1v12M1 7h12" stroke="currentColor" stroke-width="1.8" stroke-linecap="round"/></svg>
          新建模版
        </button>
      </div>
    </header>

    <div class="tpl-search">
      <div class="tpl-search__field">
        <svg class="tpl-search__icon" width="15" height="15" viewBox="0 0 15 15" fill="none">
          <circle cx="6.5" cy="6.5" r="5.5" stroke="currentColor" stroke-width="1.4"/>
          <path d="M10.5 10.5L14 14" stroke="currentColor" stroke-width="1.4" stroke-linecap="round"/>
        </svg>
        <input v-model="queryParams.templateName" class="tpl-search__input" placeholder="搜索模版名称…" @keyup.enter="handleQuery" />
        <button type="button" v-if="queryParams.templateName" class="tpl-search__clear" @click="queryParams.templateName = ''; handleQuery()">✕</button>
      </div>
      <input v-model="queryParams.templateCode" class="tpl-search__code" placeholder="模版编码" @keyup.enter="handleQuery" />
      <select v-model="queryParams.status" class="tpl-select" @change="handleQuery">
        <option value="">全部状态</option>
        <option value="0">正常</option>
        <option value="1">停用</option>
      </select>
      <button type="button" class="apple-btn apple-btn--ghost" @click="resetQuery">重置</button>
    </div>

    <div class="tpl-table-wrap" v-loading="loading">
      <el-table :data="templateList" class="tpl-table" empty-text="暂无应用模版">
        <el-table-column label="名称" min-width="200" show-overflow-tooltip>
          <template #default="{ row }">
            <div class="tpl-name-cell">
              <span class="tpl-name-cell__text">{{ row.templateName }}</span>
              <span v-if="row.isDefault === '1'" class="default-tag">默认</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="编码" width="150">
          <template #default="{ row }">
            <span class="mono-text">{{ row.templateCode }}</span>
          </template>
        </el-table-column>
        <el-table-column label="版本" width="100" align="center">
          <template #default="{ row }">
            <span class="mono-text">v{{ row.version }}</span>
          </template>
        </el-table-column>
        <el-table-column label="包大小" width="110" align="center">
          <template #default="{ row }">
            <span class="size-text">{{ formatSize(row.fileSize) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="排序" width="70" align="center" prop="sort" />
        <el-table-column label="状态" width="90" align="center">
          <template #default="{ row }">
            <!-- RuoYi 约定:0 正常 / 1 停用;active-value 用 '0' 让「正常」显示为打开 -->
            <el-switch
              v-model="row.status"
              active-value="0"
              inactive-value="1"
              @change="handleToggle(row)"
              v-hasPermi="['ai:appTemplate:edit']"
            />
          </template>
        </el-table-column>
        <el-table-column label="更新时间" width="160" align="center">
          <template #default="{ row }">
            <span class="time-cell">{{ parseTime(row.updateTime) || '—' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="150" align="center" fixed="right">
          <template #default="{ row }">
            <el-tooltip content="编辑" placement="top">
              <el-button link type="primary" icon="Edit" @click="handleUpdate(row)" v-hasPermi="['ai:appTemplate:edit']" />
            </el-tooltip>
            <el-tooltip content="下载包" placement="top">
              <el-button link type="primary" icon="Download" @click="handleDownload(row)" v-hasPermi="['ai:appTemplate:query']" />
            </el-tooltip>
            <el-tooltip content="删除" placement="top">
              <el-button link type="primary" icon="Delete" @click="handleDelete(row)" v-hasPermi="['ai:appTemplate:remove']" />
            </el-tooltip>
          </template>
        </el-table-column>
      </el-table>
    </div>

    <div v-show="total > 0" class="tpl-pagination">
      <pagination :total="total" v-model:page="queryParams.pageNum" v-model:limit="queryParams.pageSize" @pagination="getList" />
    </div>

    <!-- 新增 / 编辑 -->
    <Teleport to="body">
      <Transition name="sheet">
        <div v-if="open" class="sheet-overlay" @click.self="cancel">
          <div class="sheet" role="dialog" aria-modal="true" aria-label="编辑应用模版">
            <div class="sheet__header">
              <h2 class="sheet__title">{{ title }}</h2>
              <button type="button" class="sheet__close" aria-label="关闭" @click="cancel">✕</button>
            </div>
            <div class="sheet__body">
              <el-form ref="templateRef" :model="form" :rules="rules" label-position="top" class="aform" @submit.prevent>
                <div class="aform__group">
                  <el-form-item :label="form.templateId ? '替换模版包(留空则不改包)' : '模版包(zip)'" prop="file">
                    <div class="upload-row">
                      <el-upload
                        :auto-upload="false"
                        :show-file-list="false"
                        :limit="1"
                        accept=".zip"
                        :on-change="onPickFile"
                      >
                        <button type="button" class="apple-btn apple-btn--ghost">选择 zip 包</button>
                      </el-upload>
                      <span v-if="pickedFile" class="file-chip">
                        {{ pickedFile.name }}
                        <button type="button" class="file-chip__clear" aria-label="移除" @click="clearFile">✕</button>
                      </span>
                    </div>
                    <div class="form-hint">
                      包内需包含清单 agenthub.template.json、index.html 与 AGENTS.md;
                      用仓库 app-templates/pack.sh 打包最稳。
                    </div>
                  </el-form-item>
                </div>

                <div class="aform__group">
                  <div class="aform__row aform__row--2">
                    <el-form-item label="模版名称" prop="templateName" class="aform__item">
                      <el-input v-model="form.templateName" placeholder="留空取包内清单里的名称" maxlength="100" />
                    </el-form-item>
                    <el-form-item label="排序" prop="sort" class="aform__item">
                      <el-input-number v-model="form.sort" :min="0" :max="9999" controls-position="right" style="width: 100%" />
                    </el-form-item>
                  </div>
                  <el-form-item label="描述" prop="description">
                    <el-input v-model="form.description" type="textarea" :rows="3" maxlength="500" placeholder="留空取包内清单里的描述" />
                  </el-form-item>
                  <div class="aform__row aform__row--2">
                    <el-form-item label="状态" prop="status" class="aform__item">
                      <el-radio-group v-model="form.status">
                        <el-radio value="0">正常</el-radio>
                        <el-radio value="1">停用</el-radio>
                      </el-radio-group>
                    </el-form-item>
                    <el-form-item label="设为默认" prop="isDefault" class="aform__item">
                      <el-switch v-model="form.isDefault" active-value="1" inactive-value="0" :disabled="form.status === '1'" />
                    </el-form-item>
                  </div>
                  <el-form-item label="备注" prop="remark">
                    <el-input v-model="form.remark" type="textarea" :rows="2" placeholder="可选,仅管理端可见" />
                  </el-form-item>
                </div>
              </el-form>
            </div>
            <div class="sheet__footer">
              <button type="button" class="apple-btn apple-btn--ghost" @click="cancel">取消</button>
              <button type="button" class="apple-btn apple-btn--primary" @click="submitForm">保存</button>
            </div>
          </div>
        </div>
      </Transition>
    </Teleport>
  </div>
</template>

<script setup name="AiAppTemplate">
import {
  listAppTemplate,
  getAppTemplate,
  addAppTemplate,
  updateAppTemplate,
  replaceAppTemplatePackage,
  changeAppTemplateStatus,
  delAppTemplate,
  downloadAppTemplate
} from '@/api/ai/appTemplate'
import { blobValidate } from '@/utils/ruoyi'
import { saveAs } from 'file-saver'
import errorCode from '@/utils/errorCode'

const { proxy } = getCurrentInstance()

const templateList = ref([])
const loading = ref(true)
const total = ref(0)
const open = ref(false)
const title = ref('')
const pickedFile = ref(null)

const MAX_PACKAGE_BYTES = 20 * 1024 * 1024

const data = reactive({
  queryParams: {
    pageNum: 1,
    pageSize: 10,
    templateName: undefined,
    templateCode: undefined,
    status: undefined
  },
  form: {},
  rules: {
    status: [{ required: true, message: '请选择状态', trigger: 'change' }]
  }
})
const { queryParams, form, rules } = toRefs(data)

function formatSize(bytes) {
  const size = Number(bytes || 0)
  if (size < 1024) return size + ' B'
  if (size < 1024 * 1024) return (size / 1024).toFixed(1) + ' KB'
  return (size / 1024 / 1024).toFixed(2) + ' MB'
}

function getList() {
  loading.value = true
  listAppTemplate(queryParams.value).then(res => {
    templateList.value = res.rows || []
    total.value = res.total || 0
  }).finally(() => { loading.value = false })
}

function handleQuery() {
  queryParams.value.pageNum = 1
  getList()
}

function resetQuery() {
  queryParams.value = {
    pageNum: 1,
    pageSize: queryParams.value.pageSize,
    templateName: undefined,
    templateCode: undefined,
    status: undefined
  }
  getList()
}

function reset() {
  form.value = {
    templateId: undefined,
    templateName: undefined,
    description: undefined,
    sort: 0,
    status: '0',
    isDefault: '0',
    remark: undefined
  }
  pickedFile.value = null
  proxy.resetForm('templateRef')
}

function handleAdd() {
  reset()
  open.value = true
  title.value = '新建应用模版'
}

function handleUpdate(row) {
  reset()
  getAppTemplate(row.templateId).then(res => {
    const d = res.data || {}
    form.value = {
      templateId: d.templateId,
      templateName: d.templateName,
      description: d.description,
      sort: d.sort == null ? 0 : d.sort,
      status: d.status || '0',
      isDefault: d.isDefault || '0',
      remark: d.remark
    }
    open.value = true
    title.value = '修改应用模版'
  })
}

function cancel() {
  open.value = false
  reset()
}

function onPickFile(uploadFile) {
  const raw = uploadFile && uploadFile.raw
  if (!raw) return
  if (!/\.zip$/i.test(raw.name || '')) {
    proxy.$modal.msgError('模版包必须是 zip 文件')
    return
  }
  if (raw.size > MAX_PACKAGE_BYTES) {
    proxy.$modal.msgError('模版包超过 20MB 上限')
    return
  }
  pickedFile.value = raw
}

function clearFile() {
  pickedFile.value = null
}

function afterSave(message) {
  proxy.$modal.msgSuccess(message)
  open.value = false
  getList()
}

function submitForm() {
  proxy.$refs['templateRef'].validate(valid => {
    if (!valid) return
    if (form.value.templateId) {
      // 编辑:字段走 JSON PUT;选了新包先替换包再存字段
      const payload = {
        templateId: form.value.templateId,
        templateName: form.value.templateName,
        description: form.value.description,
        sort: form.value.sort,
        status: form.value.status,
        isDefault: form.value.isDefault,
        remark: form.value.remark
      }
      if (pickedFile.value) {
        const fd = new FormData()
        fd.append('file', pickedFile.value)
        replaceAppTemplatePackage(form.value.templateId, fd)
          .then(() => updateAppTemplate(payload))
          .then(() => afterSave('修改成功'))
      } else {
        updateAppTemplate(payload).then(() => afterSave('修改成功'))
      }
      return
    }
    // 新建:包必选,字段走同一个 multipart 请求
    if (!pickedFile.value) {
      proxy.$modal.msgWarning('请选择模版包(zip)')
      return
    }
    const fd = new FormData()
    fd.append('file', pickedFile.value)
    if (form.value.templateName) fd.append('templateName', form.value.templateName)
    if (form.value.description) fd.append('description', form.value.description)
    if (form.value.sort !== undefined && form.value.sort !== null) fd.append('sort', form.value.sort)
    fd.append('status', form.value.status || '0')
    fd.append('isDefault', form.value.isDefault || '0')
    if (form.value.remark) fd.append('remark', form.value.remark)
    addAppTemplate(fd).then(() => afterSave('新增成功'))
  })
}

function handleToggle(row) {
  const next = row.status
  if (next === '1') {
    proxy.$modal.confirm('停用后默认标记会被清除,确认停用「' + row.templateName + '」吗?').then(() => {
      return changeAppTemplateStatus(row.templateId, '1')
    }).then(() => {
      proxy.$modal.msgSuccess('已停用')
      getList()
    }).catch(() => {
      row.status = '0'
    })
    return
  }
  changeAppTemplateStatus(row.templateId, '0').then(() => {
    proxy.$modal.msgSuccess('已启用')
    getList()
  }).catch(() => {
    row.status = '1'
  })
}

function handleDownload(row) {
  downloadAppTemplate(row.templateId).then(async data => {
    const isBlob = blobValidate(data)
    if (isBlob) {
      saveAs(new Blob([data]), row.templateCode + '-' + row.version + '.zip')
    } else {
      const rspObj = JSON.parse(await data.text())
      proxy.$modal.msgError(errorCode[rspObj.code] || rspObj.msg || '下载失败')
    }
  }).catch(() => {})
}

function handleDelete(row) {
  proxy.$modal.confirm('确认删除模版「' + row.templateName + '」?磁盘上的包会保留。').then(() => {
    return delAppTemplate(row.templateId)
  }).then(() => {
    proxy.$modal.msgSuccess('删除成功')
    getList()
  }).catch(() => {})
}

getList()
</script>

<style scoped lang="scss">
@use '../../../assets/styles/ai-tokens.scss' as *;

$spring: cubic-bezier(0.34, 1.56, 0.64, 1);

.tpl-page {
  font-family: $font; padding: 40px 48px; min-height: calc(100vh - 84px); -webkit-font-smoothing: antialiased;
  background: var(--ai-page-bg);
  @media (max-width: 768px) { padding: 24px 16px; }
}

.tpl-header {
  display: flex; align-items: baseline; justify-content: space-between; margin-bottom: 28px;
  &__left { display: flex; align-items: baseline; gap: 12px; }
  &__title { font-size: 34px; font-weight: 700; color: $text; letter-spacing: -0.4px; margin: 0; }
  &__count { font-size: 15px; color: $gray; }
}

.apple-btn {
  display: inline-flex; align-items: center; gap: 6px; font-family: $font; font-size: 14px; font-weight: 500;
  border: none; border-radius: 980px; padding: 8px 18px; cursor: pointer; transition: all 0.2s $ease; outline: none;
  &:active { transform: scale(0.96); }
  &--add, &--primary { background: $blue; color: #fff; padding: 10px 24px; box-shadow: 0 2px 10px rgba(10,132,255,0.32); &:hover { background: #0071e3; } }
  &--ghost { background: transparent; color: $blue; padding: 10px 16px; &:hover { background: rgba(10,132,255,0.08); } }
}

.tpl-search {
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
  &__code {
    height: 38px; width: 160px; padding: 0 14px; border: none; border-radius: 980px;
    background: var(--ai-search-bg); font-size: 14px; font-family: $font; color: $text; outline: none;
    box-shadow: 0 1px 3px var(--ai-border);
    &::placeholder { color: $gray2; }
    &:focus { background: var(--ai-card-bg); box-shadow: 0 0 0 4px rgba(10,132,255,0.12); }
  }
}
.tpl-select {
  height: 36px; padding: 0 28px 0 12px; border: none; border-radius: 8px; background: var(--ai-search-bg);
  box-shadow: 0 1px 3px var(--ai-border);
  font-size: 13px; font-family: $font; color: $text; appearance: none; cursor: pointer; outline: none;
  background-image: url("data:image/svg+xml,%3Csvg width='10' height='6' viewBox='0 0 10 6' fill='none' xmlns='http://www.w3.org/2000/svg'%3E%3Cpath d='M1 1l4 4 4-4' stroke='%238E8E93' stroke-width='1.5' stroke-linecap='round' stroke-linejoin='round'/%3E%3C/svg%3E");
  background-repeat: no-repeat; background-position: right 10px center;
}

.tpl-table-wrap {
  background: var(--ai-card-bg); border: 1px solid var(--ai-border); border-radius: 16px;
  box-shadow: 0 1px 2px var(--ai-fill-2); overflow: hidden; padding: 4px 0;
}
.tpl-table {
  :deep(.el-table__header th) {
    background: transparent; color: $gray; font-weight: 600; font-size: 12px;
  }
  :deep(.el-table__row td) { border-color: var(--ai-fill-2); }
}
.tpl-pagination { margin-top: 24px; display: flex; justify-content: center; }

.tpl-name-cell { display: inline-flex; align-items: center; gap: 8px; max-width: 100%;
  &__text { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; font-weight: 500; color: $text; }
}
.default-tag {
  flex-shrink: 0; font-size: 11px; font-weight: 600; line-height: 1;
  color: #C24A00; background: rgba(255,159,10,0.14); border-radius: 6px; padding: 3px 6px;
}
.mono-text { font-family: $mono; font-size: 12.5px; color: $text2; }
.size-text { font-size: 12.5px; color: $text2; font-variant-numeric: tabular-nums; }
.time-cell { font-size: 12px; color: $text2; font-variant-numeric: tabular-nums; }

.upload-row { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; }
.file-chip {
  display: inline-flex; align-items: center; gap: 8px; font-size: 12.5px; color: $text;
  background: var(--ai-fill-2); border-radius: 8px; padding: 5px 10px; max-width: 100%;
  &__clear {
    border: none; background: transparent; color: $gray2; cursor: pointer; font-size: 10px; padding: 0;
    &:hover { color: $red; }
  }
}
.form-hint { margin-top: 6px; font-size: 12px; color: $gray; line-height: 1.6; }

/* Sheet */
.sheet-overlay { position: fixed; inset: 0; z-index: 2000; background: var(--ai-overlay); backdrop-filter: blur(5px); display: flex; align-items: center; justify-content: center; padding: 32px; }
.sheet {
  width: 100%; max-width: 680px; height: min(820px, 92vh); background: var(--ai-card-bg);
  border-radius: 20px; box-shadow: var(--ai-shadow-sheet);
  display: flex; flex-direction: column; overflow: hidden;
  &__header { display: flex; align-items: center; justify-content: space-between; padding: 22px 28px 0; flex-shrink: 0; }
  &__title { font-size: 21px; font-weight: 700; color: $text; margin: 0; }
  &__close { width: 28px; height: 28px; border: none; border-radius: 50%; background: var(--ai-fill-3); color: $gray; font-size: 12px; cursor: pointer; display: flex; align-items: center; justify-content: center; &:hover { background: var(--ai-hover-strong); color: $text; } }
  &__body { flex: 1; min-height: 0; overflow-y: auto; padding: 18px 28px 24px;
    &::-webkit-scrollbar { width: 5px; } &::-webkit-scrollbar-thumb { background: var(--ai-border-4); border-radius: 3px; } }
  &__footer { display: flex; justify-content: flex-end; gap: 10px; padding: 14px 28px 22px; border-top: 1px solid var(--ai-fill-3); flex-shrink: 0; }
}
.sheet-enter-active { transition: all 0.35s $spring; }
.sheet-leave-active { transition: all 0.2s ease-in; }
.sheet-enter-from { opacity: 0; .sheet { transform: scale(0.92) translateY(20px); opacity: 0; } }
.sheet-leave-to { opacity: 0; .sheet { transform: scale(0.96); opacity: 0; } }

.aform {
  :deep(.el-form-item) { margin-bottom: 14px; }
  :deep(.el-form-item__label) { font-size: 13px; font-weight: 500; color: $text2; padding-bottom: 4px; }
  :deep(.el-input__wrapper), :deep(.el-textarea__inner) {
    border-radius: $radius-sm; background: var(--ai-input-bg); box-shadow: 0 0 0 1px var(--ai-border-3) inset; transition: all 0.2s $ease;
    &:hover { box-shadow: 0 0 0 1px var(--ai-border-4) inset; }
    &.is-focus, &:focus { background: var(--ai-card-bg); box-shadow: 0 0 0 4px rgba(10,132,255,0.12), 0 0 0 1px $blue inset; }
  }
  &__group { background: var(--ai-fill-1); border-radius: $radius; padding: 16px 20px; margin-bottom: 12px; }
  &__row--2 { display: grid; grid-template-columns: 1fr 1fr; gap: 0 14px; @media (max-width: 600px) { grid-template-columns: 1fr; } }
  &__item { flex: 1; }
}
</style>
