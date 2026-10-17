<script setup>
/**
 * 应用助手的「历史对话」页。
 *
 * <p>原来是一个从头部展开的内嵌下拉(挤在标题下面,最多 38% 高),窄卡片里既看不清
 * 也点不准。这里按 baize 的形态改成**独立页面**:整张卡片让给列表,自己做标题栏 +
 * 搜索 + 按时间分组,返回即回对话。浮在上面而不是 v-if 换掉对话区,是为了保住 ChatBody
 * 的挂载状态(切回来不重新拉时间线、不闪)。
 *
 * <p>搜索走后端 `title like`(会话列表接口本来就支持),不是本地过滤 —— 本地只能过滤
 * 已经拉到的那 100 条,搜不到更早的。
 */
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { confirmDanger, toast } from '@agenthub-cloud/ui'
import { delSession, listSession } from '../api/session'

const props = defineProps({
  /** 运行项目:助手的历史只在这个项目里,projectId 就是隔离边界 */
  projectId: { type: [Number, String], default: null },
  /** 当前对话,列表里高亮 */
  currentSessionId: { type: String, default: '' }
})

const emit = defineEmits(['back', 'select', 'new-session', 'removed'])

/** 一页拉多少:卡片里滚十几屏足够,更早的用搜索找 */
const PAGE_SIZE = 100

const sessions = ref([])
const total = ref(0)
const loading = ref(false)
const query = ref('')

let searchTimer = 0
watch(query, () => {
  globalThis.clearTimeout(searchTimer)
  searchTimer = globalThis.setTimeout(load, 220)
})

watch(() => props.projectId, () => {
  query.value = ''
  load()
}, { immediate: true })

onBeforeUnmount(() => globalThis.clearTimeout(searchTimer))

async function load() {
  if (!props.projectId) {
    sessions.value = []
    total.value = 0
    return
  }
  loading.value = true
  try {
    const params = { pageNum: 1, pageSize: PAGE_SIZE, projectId: props.projectId }
    const keyword = query.value.trim()
    if (keyword) params.title = keyword
    const res = await listSession(params)
    sessions.value = (Array.isArray(res?.rows) ? res.rows : []).filter(row => row?.sessionId)
    total.value = Number(res?.total || sessions.value.length)
  } catch (error) {
    sessions.value = []
    total.value = 0
  } finally {
    loading.value = false
  }
}

function label(row) {
  return (row?.title || '').trim() || '未命名对话'
}

/** 排序/分组都用「最近动过」,不是创建时间:聊过的老会话要能回到最上面 */
function touchedAt(row) {
  const raw = row?.updateTime || row?.createTime
  const time = raw ? new Date(String(raw).replace(' ', 'T')).getTime() : 0
  return Number.isFinite(time) ? time : 0
}

function startOfDay(offsetDays = 0) {
  const date = new Date()
  date.setHours(0, 0, 0, 0)
  date.setDate(date.getDate() - offsetDays)
  return date.getTime()
}

const groups = computed(() => {
  const buckets = [
    { key: 'today', label: '今天', min: startOfDay(0) },
    { key: 'yesterday', label: '昨天', min: startOfDay(1) },
    { key: 'week', label: '最近 7 天', min: startOfDay(7) },
    { key: 'older', label: '更早', min: 0 }
  ]
  const rows = [...sessions.value].sort((a, b) => touchedAt(b) - touchedAt(a))
  const map = new Map(buckets.map(bucket => [bucket.key, []]))
  for (const row of rows) {
    const time = touchedAt(row)
    const hit = buckets.find(bucket => time >= bucket.min)
    map.get(hit ? hit.key : 'older').push(row)
  }
  return buckets
    .map(bucket => ({ ...bucket, rows: map.get(bucket.key) }))
    .filter(bucket => bucket.rows.length)
})

/** 今天只给时间,昨天给「昨天 HH:mm」,更早给日期 —— 窄卡片里塞不下完整时间戳 */
function timeOf(row) {
  const time = touchedAt(row)
  if (!time) return ''
  const date = new Date(time)
  const hh = String(date.getHours()).padStart(2, '0')
  const mm = String(date.getMinutes()).padStart(2, '0')
  const today = startOfDay(0)
  if (time >= today) return `${hh}:${mm}`
  if (time >= startOfDay(1)) return `昨天 ${hh}:${mm}`
  const month = String(date.getMonth() + 1).padStart(2, '0')
  const day = String(date.getDate()).padStart(2, '0')
  return `${month}-${day} ${hh}:${mm}`
}

function open(row) {
  // 整行传出去:切过去时要恢复这条会话自己挂的知识库(见 AppAssistantPanel.switchSession)
  emit('select', row)
}

async function remove(row) {
  const ok = await confirmDanger('删除对话', `确定删除「${label(row)}」吗?对话记录将被移除,此操作不可撤销。`, {
    okLabel: '删除',
    cancelLabel: '取消'
  })
  if (!ok) return
  try {
    await delSession(row.sessionId)
  } catch (error) {
    toast(error?.msg || error?.message || '删除失败,请重试')
    return
  }
  sessions.value = sessions.value.filter(item => item.sessionId !== row.sessionId)
  total.value = Math.max(0, total.value - 1)
  emit('removed', row.sessionId)
}

</script>

<template>
  <div class="ia-hist" role="dialog" aria-label="历史对话">
    <header class="ia-hist__head">
      <button type="button" class="ia-hist__icon" title="返回对话" aria-label="返回对话" @click="emit('back')">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
          <path d="M15 5l-7 7 7 7"/>
        </svg>
      </button>
      <span class="ia-hist__title">历史对话</span>
      <span v-if="!loading" class="ia-hist__count">{{ total }} 条</span>
      <button type="button" class="ia-hist__new" title="开始新对话" @click="emit('new-session')">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round">
          <path d="M12 5v14M5 12h14"/>
        </svg>
        <span>新对话</span>
      </button>
    </header>

    <div class="ia-hist__search">
      <svg class="ia-hist__search-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round">
        <circle cx="11" cy="11" r="6.5"/>
        <path d="M16 16l4.5 4.5"/>
      </svg>
      <input
        v-model="query"
        class="ia-hist__input"
        type="search"
        placeholder="搜索对话标题…"
        spellcheck="false"
      />
      <button v-if="query" type="button" class="ia-hist__clear" title="清空" aria-label="清空" @click="query = ''">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round">
          <path d="M6 6l12 12M18 6L6 18"/>
        </svg>
      </button>
    </div>

    <div class="ia-hist__list">
      <div v-if="loading" class="ia-hist__hint">加载中…</div>
      <template v-else-if="groups.length">
        <section v-for="group in groups" :key="group.key" class="ia-hist__group">
          <h4 class="ia-hist__group-title">{{ group.label }}</h4>
          <div
            v-for="row in group.rows"
            :key="row.sessionId"
            class="ia-hist__row"
            :class="{ 'is-current': row.sessionId === currentSessionId }"
          >
            <button type="button" class="ia-hist__item" :title="label(row)" @click="open(row)">
              <span class="ia-hist__name">{{ label(row) }}</span>
              <span class="ia-hist__time">{{ timeOf(row) }}</span>
            </button>
            <button
              type="button"
              class="ia-hist__del"
              title="删除这条对话"
              aria-label="删除这条对话"
              @click.stop="remove(row)"
            >
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
                <path d="M4 7h16M9 7V4h6v3M6 7l1 13h10l1-13"/>
              </svg>
            </button>
          </div>
        </section>
        <p v-if="total > sessions.length" class="ia-hist__more">
          只显示最近 {{ sessions.length }} 条,更早的用上面的搜索找
        </p>
      </template>
      <div v-else class="ia-hist__empty">
        <p class="ia-hist__empty-title">{{ query ? '没有匹配的对话' : '还没有历史对话' }}</p>
        <p class="ia-hist__empty-hint">{{ query ? '换个词试试,只按标题匹配' : '问第一句,这里就会出现记录' }}</p>
      </div>
    </div>
  </div>
</template>

<style scoped lang="scss">
.ia-hist {
  position: absolute;
  inset: 0;
  z-index: 5;
  display: flex;
  flex-direction: column;
  background: var(--ai-sheet-bg, #ffffff);
}

.ia-hist__head {
  flex: none;
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 8px 8px 8px 6px;
  border-bottom: 1px solid var(--ai-border-2, rgba(30, 64, 175, 0.12));
}

.ia-hist__icon {
  flex: none;
  width: 26px;
  height: 26px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  padding: 0;
  border: none;
  border-radius: var(--radius-sm, 8px);
  background: transparent;
  color: var(--ai-text3, #64748b);
  cursor: pointer;
  transition: background-color var(--duration-fast, 140ms) var(--ease-out, ease-out);

  svg { width: 16px; height: 16px; }

  &:hover {
    background: var(--ai-hover, rgba(37, 99, 235, 0.06));
    color: var(--accent, #2563eb);
  }
}

.ia-hist__title {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--ai-text, #0f172a);
}

.ia-hist__count {
  font-size: 11px;
  color: var(--ai-text3, #94a3b8);
}

.ia-hist__new {
  flex: none;
  margin-left: auto;
  display: inline-flex;
  align-items: center;
  gap: 3px;
  height: 24px;
  padding: 0 9px 0 7px;
  border: 1px solid var(--ai-border-2, rgba(30, 64, 175, 0.12));
  border-radius: 999px;
  background: var(--ai-card-off, #f7faff);
  font-size: 11.5px;
  color: var(--ai-text2, #475569);
  cursor: pointer;
  transition:
    background-color var(--duration-fast, 140ms) var(--ease-out, ease-out),
    border-color var(--duration-fast, 140ms) var(--ease-out, ease-out),
    color var(--duration-fast, 140ms) var(--ease-out, ease-out);

  svg { width: 12px; height: 12px; }

  &:hover {
    background: var(--accent-weak, rgba(37, 99, 235, 0.1));
    border-color: var(--accent-border, rgba(37, 99, 235, 0.28));
    color: var(--accent, #2563eb);
  }
}

.ia-hist__search {
  flex: none;
  position: relative;
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 8px 10px;
  border-bottom: 1px solid var(--ai-border-1, rgba(30, 64, 175, 0.06));
}

.ia-hist__search-icon {
  position: absolute;
  left: 19px;
  width: 13px;
  height: 13px;
  color: var(--ai-text3, #94a3b8);
  pointer-events: none;
}

.ia-hist__input {
  flex: 1;
  min-width: 0;
  height: 28px;
  padding: 0 26px 0 26px;
  border: 1px solid var(--ai-border-3, rgba(30, 64, 175, 0.16));
  border-radius: 999px;
  background: var(--ai-input-bg, #ffffff);
  font-size: 12px;
  color: var(--ai-text, #0f172a);
  outline: none;
  transition:
    border-color var(--duration-fast, 140ms) var(--ease-out, ease-out),
    box-shadow var(--duration-fast, 140ms) var(--ease-out, ease-out);

  &::placeholder { color: var(--ai-text3, #94a3b8); }

  &:focus {
    border-color: var(--accent, #2563eb);
    box-shadow: 0 0 0 3px var(--accent-weak, rgba(37, 99, 235, 0.1));
  }

  &::-webkit-search-cancel-button { display: none; }
}

.ia-hist__clear {
  position: absolute;
  right: 16px;
  width: 18px;
  height: 18px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  padding: 0;
  border: none;
  border-radius: 50%;
  background: transparent;
  color: var(--ai-text3, #94a3b8);
  cursor: pointer;

  svg { width: 11px; height: 11px; }

  &:hover { color: var(--ai-text, #0f172a); }
}

.ia-hist__list {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  overscroll-behavior: contain;
  padding: 4px 0 10px;
}

.ia-hist__group-title {
  /* 吸顶:列表滚起来以后「今天/昨天」还在,不然分组信息全靠记忆 */
  position: sticky;
  top: 0;
  z-index: 1;
  margin: 0;
  padding: 8px 12px 4px;
  font-size: 10.5px;
  font-weight: 600;
  letter-spacing: 0.04em;
  color: var(--ai-text3, #94a3b8);
  background: var(--ai-sheet-bg, #ffffff);
}

.ia-hist__row {
  position: relative;
  display: flex;
  align-items: center;
  border-radius: 0;
  transition: background-color 150ms var(--ease-out, cubic-bezier(0.2, 0.8, 0.2, 1));

  /* 左侧强调条:当前会话常驻,hover 时淡出一半 —— 比整行变色更轻 */
  &::before {
    content: '';
    position: absolute;
    left: 0;
    top: 6px;
    bottom: 6px;
    width: 2px;
    border-radius: 0 2px 2px 0;
    background: var(--accent, #2563eb);
    opacity: 0;
    transform: scaleY(0.4);
    transition:
      opacity 150ms var(--ease-out, cubic-bezier(0.2, 0.8, 0.2, 1)),
      transform 200ms var(--ease-out, cubic-bezier(0.2, 0.8, 0.2, 1));
  }

  &:hover {
    background: var(--ai-hover, rgba(37, 99, 235, 0.06));

    &::before { opacity: 0.45; transform: scaleY(1); }
  }

  &.is-current {
    background: var(--accent-weak, rgba(37, 99, 235, 0.1));

    &::before { opacity: 1; transform: scaleY(1); }
  }

  /* 鼠标在行上才露出删除,避免每行都挂个红叉 */
  .ia-hist__del { opacity: 0; transform: translateX(3px); }
  &:hover .ia-hist__del,
  &:focus-within .ia-hist__del { opacity: 1; transform: none; }
}

.ia-hist__item {
  flex: 1;
  min-width: 0;
  display: flex;
  align-items: baseline;
  gap: 8px;
  padding: 8px 12px;
  border: none;
  background: transparent;
  text-align: left;
  cursor: pointer;
}

.ia-hist__name {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 12px;
  color: var(--ai-text, #0f172a);
}

.ia-hist__time {
  flex: none;
  font-size: 10.5px;
  color: var(--ai-text3, #94a3b8);
}

.ia-hist__del {
  flex: none;
  width: 26px;
  height: 26px;
  margin-right: 6px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  padding: 0;
  border: none;
  border-radius: var(--radius-sm, 8px);
  background: transparent;
  color: var(--ai-text3, #94a3b8);
  cursor: pointer;
  transition:
    background-color var(--duration-fast, 140ms) var(--ease-out, ease-out),
    color var(--duration-fast, 140ms) var(--ease-out, ease-out),
    opacity 150ms var(--ease-out, cubic-bezier(0.2, 0.8, 0.2, 1)),
    transform 150ms var(--ease-out, cubic-bezier(0.2, 0.8, 0.2, 1));

  svg { width: 13px; height: 13px; }

  &:hover {
    background: rgba(220, 38, 38, 0.1);
    color: #dc2626;
  }

  /* 触摸/键盘也要能删:聚焦时同样可见 */
  &:focus-visible { opacity: 1; }
}

.ia-hist__hint,
.ia-hist__more {
  margin: 0;
  padding: 10px 12px;
  font-size: 11px;
  color: var(--ai-text3, #94a3b8);
  text-align: center;
}

@keyframes ia-hist-rise {
  from { opacity: 0; transform: translateY(6px); }
  to { opacity: 1; transform: none; }
}

.ia-hist__empty {
  padding: 40px 20px;
  text-align: center;
  animation: ia-hist-rise 320ms var(--ease-out, cubic-bezier(0.2, 0.8, 0.2, 1)) backwards;
}

.ia-hist__empty-title {
  margin: 0 0 4px;
  font-size: 12.5px;
  font-weight: 600;
  color: var(--ai-text2, #475569);
}

.ia-hist__empty-hint {
  margin: 0;
  font-size: 11px;
  line-height: 1.7;
  color: var(--ai-text3, #94a3b8);
}

.ia-hist__list::-webkit-scrollbar { width: 8px; }
.ia-hist__list::-webkit-scrollbar-thumb {
  border: 2px solid transparent;
  border-radius: 999px;
  background-clip: content-box;
  background-color: var(--ai-border-3, rgba(30, 64, 175, 0.16));
}
</style>
