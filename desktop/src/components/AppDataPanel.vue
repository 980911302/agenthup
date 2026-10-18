<script setup>
import { computed, ref, watch } from 'vue'
import { toast } from '@agenthub-cloud/ui'
import { listAppDataRows, listAppDataTables } from '../api/app'

/**
 * 预览面板的「数据」页:看这个应用的数据表与行。
 *
 * <p>为什么需要它:智能体建表、写数据都发生在看不见的地方,搭完之后没有地方能确认
 * 「表建对了没有、数据是不是真的进来了」,只能靠再问智能体一遍。这一页把控制面
 * 的只读接口(`/ai/app/{id}/data/**`,仅归属人)铺成表清单 + 行浏览。
 *
 * <p>刻意不做写操作:改数据要么由应用自己的页面(应用令牌)完成,要么让智能体用工具做。
 * 这里多一条写入通道,就等于绕开应用自己的校验与权限设计。
 */
const props = defineProps({
  appId: { type: [Number, String], default: null },
  /** 只有切到这一页时才去拉数据(打开预览不该顺带查库) */
  active: { type: Boolean, default: false }
})

const PAGE_SIZE = 50

const loading = ref(false)
const errorText = ref('')
const disabledHint = ref('')
const tables = ref([])

/** 当前打开的表;null = 表清单视图 */
const current = ref(null)
const rows = ref([])
const columns = ref([])
const total = ref(0)
const offset = ref(0)
const rowsLoading = ref(false)

const pageCount = computed(() => Math.max(1, Math.ceil(total.value / PAGE_SIZE)))
const pageIndex = computed(() => Math.floor(offset.value / PAGE_SIZE) + 1)

async function loadTables() {
  const appId = props.appId
  if (!appId) return
  loading.value = true
  errorText.value = ''
  disabledHint.value = ''
  try {
    const res = await listAppDataTables(appId)
    const data = res?.data || {}
    tables.value = Array.isArray(data.tables) ? data.tables : []
    if (data.enabled === false) disabledHint.value = data.message || '当前环境未启用应用数据层'
  } catch (error) {
    tables.value = []
    errorText.value = error?.msg || error?.message || '数据表加载失败'
  } finally {
    loading.value = false
  }
}

async function openTable(table) {
  current.value = table
  offset.value = 0
  await loadRows()
}

function backToList() {
  current.value = null
  rows.value = []
  columns.value = []
  total.value = 0
}

async function loadRows() {
  const table = current.value
  if (!table || !props.appId) return
  rowsLoading.value = true
  try {
    const res = await listAppDataRows(props.appId, table.name, { limit: PAGE_SIZE, offset: offset.value })
    const data = res?.data || {}
    rows.value = Array.isArray(data.rows) ? data.rows : []
    columns.value = Array.isArray(data.columns) ? data.columns : (table.columns || [])
    total.value = Number(data.total || 0)
  } catch (error) {
    toast(error?.msg || error?.message || '数据加载失败')
    rows.value = []
  } finally {
    rowsLoading.value = false
  }
}

function prevPage() {
  if (offset.value <= 0) return
  offset.value = Math.max(0, offset.value - PAGE_SIZE)
  void loadRows()
}

function nextPage() {
  if (offset.value + PAGE_SIZE >= total.value) return
  offset.value += PAGE_SIZE
  void loadRows()
}

// 切到「数据」页才拉;换应用重置回表清单
watch(() => [props.active, props.appId], ([active]) => {
  if (!active) return
  backToList()
  void loadTables()
}, { immediate: true })

/** 列头提示:类型 + 可空,不用再点开才知道 */
function columnHint(column) {
  return `${column.name} · ${column.type}${column.nullable ? ' · 可空' : ' · 非空'}`
}

/** 单元格文本:null 交给模板显示占位,对象/数组拍平成短 JSON */
function cellText(value) {
  if (value === null || value === undefined) return ''
  if (typeof value === 'boolean') return value ? '是' : '否'
  if (typeof value === 'object') {
    try {
      const text = JSON.stringify(value)
      return text.length > 120 ? text.slice(0, 120) + '…' : text
    } catch (error) {
      return String(value)
    }
  }
  return String(value)
}

/** 时间戳压成 MM-DD HH:mm,窄表格里给内容让位 */
function formatTime(value) {
  const text = String(value)
  if (!/^\d{4}-\d{2}-\d{2}T/.test(text)) return text
  const date = new Date(text)
  if (Number.isNaN(date.getTime())) return text
  const pad = num => String(num).padStart(2, '0')
  return `${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}`
}

function isTimeColumn(name) {
  return name === 'created_at' || name.endsWith('_at')
}
</script>

<template>
  <div class="app-data">
    <!-- 表清单 -->
    <template v-if="!current">
      <header class="app-data__head">
        <span class="app-data__title">
          数据表
          <em v-if="tables.length">{{ tables.length }} 张</em>
        </span>
        <button type="button" class="app-data__ghost" :disabled="loading" title="重新读取表结构" @click="loadTables">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" :class="{ 'is-spinning': loading }">
            <path d="M20 11a8 8 0 1 0-2.34 6M20 5v6h-6"/>
          </svg>
          <span>刷新</span>
        </button>
      </header>

      <div v-if="loading && !tables.length" class="app-data__hint">
        <span class="spinner" aria-hidden="true"></span>
        <span>正在读取数据表…</span>
      </div>
      <div v-else-if="errorText" class="app-data__hint app-data__hint--error">{{ errorText }}</div>
      <div v-else-if="disabledHint" class="app-data__hint">
        <p class="app-data__empty-title">这台服务器没有接应用数据层</p>
        <p class="app-data__empty-sub">{{ disabledHint }}</p>
      </div>
      <div v-else-if="!tables.length" class="app-data__hint">
        <p class="app-data__empty-title">这个应用还没有数据表</p>
        <p class="app-data__empty-sub">让智能体建表(appDataCreateTable),建好后这里就能看到结构与数据</p>
      </div>
      <div v-else class="app-data__list">
        <button
          v-for="table in tables"
          :key="table.name"
          type="button"
          class="app-data__table"
          :title="`查看 ${table.name} 的数据`"
          @click="openTable(table)"
        >
          <span class="app-data__table-icon" aria-hidden="true">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
              <rect x="3" y="5" width="18" height="14" rx="2"/>
              <path d="M3 10h18M9 10v9"/>
            </svg>
          </span>
          <span class="app-data__table-main">
            <span class="app-data__table-name">{{ table.name }}</span>
            <span class="app-data__table-meta">{{ table.rowCount }} 行 · {{ (table.columns || []).length }} 列</span>
          </span>
          <span class="app-data__chev" aria-hidden="true">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
              <path d="M9 5l7 7-7 7"/>
            </svg>
          </span>
        </button>
      </div>
    </template>

    <!-- 行浏览 -->
    <template v-else>
      <header class="app-data__head">
        <button type="button" class="app-data__ghost" title="回到表清单" @click="backToList">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
            <path d="M15 5l-7 7 7 7"/>
          </svg>
          <span>全部表</span>
        </button>
        <span class="app-data__title app-data__title--table">
          {{ current.name }}
          <em>共 {{ total }} 行</em>
        </span>
        <button type="button" class="app-data__ghost app-data__ghost--icon" :disabled="rowsLoading" title="重新读取" @click="loadRows">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" :class="{ 'is-spinning': rowsLoading }">
            <path d="M20 11a8 8 0 1 0-2.34 6M20 5v6h-6"/>
          </svg>
        </button>
      </header>

      <div class="app-data__grid-wrap">
        <div v-if="rowsLoading && !rows.length" class="app-data__hint">
          <span class="spinner" aria-hidden="true"></span>
          <span>正在读取…</span>
        </div>
        <div v-else-if="!rows.length" class="app-data__hint">
          <p class="app-data__empty-title">这张表还没有数据</p>
          <p class="app-data__empty-sub">应用页面写入后就会出现在这里</p>
        </div>
        <table v-else class="app-data__grid">
          <thead>
            <tr>
              <th v-for="column in columns" :key="column.name" :title="columnHint(column)">
                <span class="app-data__th-name">{{ column.name }}</span>
                <span class="app-data__th-type">{{ column.type }}</span>
              </th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="(row, index) in rows" :key="index">
              <td v-for="column in columns" :key="column.name">
                <span v-if="row[column.name] === null || row[column.name] === undefined" class="app-data__null">—</span>
                <span v-else-if="isTimeColumn(column.name)" class="app-data__time">{{ formatTime(row[column.name]) }}</span>
                <span v-else class="app-data__cell" :title="cellText(row[column.name])">{{ cellText(row[column.name]) }}</span>
              </td>
            </tr>
          </tbody>
        </table>
      </div>

      <footer v-if="total > PAGE_SIZE" class="app-data__pager">
        <button type="button" :disabled="offset <= 0 || rowsLoading" @click="prevPage">上一页</button>
        <span>{{ pageIndex }} / {{ pageCount }}</span>
        <button type="button" :disabled="offset + PAGE_SIZE >= total || rowsLoading" @click="nextPage">下一页</button>
      </footer>
    </template>
  </div>
</template>

<style scoped lang="scss">
.app-data {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  background: var(--bg-elevated, #ffffff);
}

.app-data__head {
  flex: none;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 10px 12px;
  border-bottom: 1px solid var(--ai-border-2, rgba(30, 64, 175, 0.12));
}

.app-data__title {
  flex: 1;
  min-width: 0;
  display: flex;
  align-items: baseline;
  gap: 6px;
  font-size: 12px;
  font-weight: 600;
  color: var(--ai-text, #0f172a);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;

  em {
    font-style: normal;
    font-weight: 400;
    font-size: 11px;
    color: var(--ai-text3, #94a3b8);
  }
}

.app-data__title--table { font-family: ui-monospace, SFMono-Regular, Menlo, monospace; }

.app-data__ghost {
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

  &:hover:not(:disabled) {
    background: var(--ai-hover, rgba(37, 99, 235, 0.06));
    color: var(--accent, #2563eb);
  }

  &:disabled { opacity: 0.55; cursor: default; }

  &--icon { padding: 0; width: 24px; justify-content: center; }
}

.app-data__list {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 8px;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.app-data__table {
  display: flex;
  align-items: center;
  gap: 10px;
  width: 100%;
  padding: 9px 10px;
  border: 1px solid var(--ai-border-2, rgba(30, 64, 175, 0.12));
  border-radius: 10px;
  background: var(--ai-sheet-bg, #ffffff);
  text-align: left;
  cursor: pointer;
  transition:
    border-color 140ms var(--ease-out, ease-out),
    background-color 140ms var(--ease-out, ease-out),
    transform 160ms var(--ease-out, ease-out);

  &:hover {
    border-color: var(--accent-border, rgba(37, 99, 235, 0.28));
    background: var(--accent-weak, rgba(37, 99, 235, 0.1));
    transform: translateX(2px);
  }
}

.app-data__table-icon {
  flex: none;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 28px;
  height: 28px;
  border-radius: 8px;
  background: var(--ai-block-bg, #eff6ff);
  color: var(--accent, #2563eb);

  svg { width: 15px; height: 15px; }
}

.app-data__table-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.app-data__table-name {
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 12.5px;
  color: var(--ai-text, #0f172a);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.app-data__table-meta { font-size: 10.5px; color: var(--ai-text3, #94a3b8); }

.app-data__chev {
  flex: none;
  display: inline-flex;
  color: var(--ai-text3, #94a3b8);

  svg { width: 13px; height: 13px; }
}

.app-data__grid-wrap {
  flex: 1;
  min-height: 0;
  overflow: auto;
}

.app-data__grid {
  width: 100%;
  border-collapse: separate;
  border-spacing: 0;
  font-size: 11.5px;

  th {
    position: sticky;
    top: 0;
    z-index: 1;
    padding: 7px 10px;
    text-align: left;
    white-space: nowrap;
    background: var(--ai-card-off, #f7faff);
    border-bottom: 1px solid var(--ai-border-2, rgba(30, 64, 175, 0.12));
    vertical-align: bottom;
  }

  td {
    padding: 6px 10px;
    border-bottom: 1px solid var(--ai-border-1, rgba(30, 64, 175, 0.06));
    color: var(--ai-text2, #475569);
    max-width: 220px;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  tbody tr:hover td { background: var(--ai-hover, rgba(37, 99, 235, 0.06)); }
}

.app-data__th-name {
  display: block;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 11px;
  font-weight: 600;
  color: var(--ai-text, #0f172a);
}

.app-data__th-type {
  display: block;
  font-weight: 400;
  font-size: 9.5px;
  color: var(--ai-text3, #94a3b8);
}

.app-data__null { color: var(--ai-text3, #94a3b8); }

.app-data__time { font-family: ui-monospace, SFMono-Regular, Menlo, monospace; font-size: 11px; }

.app-data__cell {
  display: block;
  overflow: hidden;
  text-overflow: ellipsis;
}

.app-data__pager {
  flex: none;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 10px;
  padding: 7px 10px;
  border-top: 1px solid var(--ai-border-2, rgba(30, 64, 175, 0.12));
  font-size: 11px;
  color: var(--ai-text3, #94a3b8);

  button {
    height: 24px;
    padding: 0 10px;
    border: 1px solid var(--ai-border-2, rgba(30, 64, 175, 0.12));
    border-radius: 999px;
    background: transparent;
    font-size: 11px;
    color: var(--ai-text2, #475569);
    cursor: pointer;

    &:hover:not(:disabled) {
      border-color: var(--accent-border, rgba(37, 99, 235, 0.28));
      color: var(--accent, #2563eb);
    }

    &:disabled { opacity: 0.45; cursor: default; }
  }
}

.app-data__hint {
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 6px;
  padding: 28px 20px;
  text-align: center;
  font-size: 11.5px;
  color: var(--ai-text3, #94a3b8);

  &--error { color: var(--danger-text, #b91c1c); }
}

.app-data__empty-title {
  margin: 0;
  font-size: 12.5px;
  font-weight: 600;
  color: var(--ai-text2, #475569);
}

.app-data__empty-sub {
  margin: 0;
  max-width: 30ch;
  line-height: 1.7;
  font-size: 11px;
  color: var(--ai-text3, #94a3b8);
  text-wrap: pretty;
}

.is-spinning { animation: app-data-spin 0.9s linear infinite; }

@keyframes app-data-spin {
  to { transform: rotate(360deg); }
}
</style>
