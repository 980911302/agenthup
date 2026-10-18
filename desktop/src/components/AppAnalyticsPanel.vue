<script setup>
import { computed, ref, watch } from 'vue'
import { toast } from '@agenthub-cloud/ui'
import { getAppStats, listAppDataTables } from '../api/app'

/**
 * 「更多 → 分析」:访问量 + 助手用量。
 *
 * <p>为什么只有这两块:Lovable 那张表里的用户/贮存/邮件/秘密/边缘函数/SQL 编辑器/日志,
 * 我们**没有对应能力**(见 docs),加出来是空壳。这两块是真正有数据的:
 * <ul>
 *   <li>访问:页面请求经过后端时按天计数(预览页 + 公网发布页都算,数据面不算);</li>
 *   <li>助手用量:应用助手就是 agent,调用次数与 token 本来就在 ai_llm_call 里。</li>
 * </ul>
 */
const props = defineProps({
  appId: { type: [Number, String], default: null },
  active: { type: Boolean, default: false }
})

const emit = defineEmits(['open-data'])

const loading = ref(false)
const errorText = ref('')
const visits = ref(null)
const assistant = ref(null)
const tableCount = ref(0)
const rowCount = ref(0)

const today = computed(() => visits.value?.today || { pv: 0, uv: 0 })
const series = computed(() => (Array.isArray(visits.value?.days) ? visits.value.days : []))
const maxPv = computed(() => Math.max(1, ...series.value.map(item => Number(item.pv) || 0)))
const totalPv = computed(() => Number(visits.value?.totalPv || 0))

async function load() {
  if (!props.appId) return
  loading.value = true
  errorText.value = ''
  const [statsResult, tableResult] = await Promise.allSettled([
    getAppStats(props.appId, { days: 7, usageDays: 30 }),
    listAppDataTables(props.appId)
  ])
  if (statsResult.status === 'fulfilled') {
    const data = statsResult.value?.data || {}
    visits.value = data.visits || null
    assistant.value = data.assistant || null
  } else {
    errorText.value = statsResult.reason?.msg || statsResult.reason?.message || '统计加载失败'
    visits.value = null
    assistant.value = null
  }
  if (tableResult.status === 'fulfilled') {
    const tables = tableResult.value?.data?.tables || []
    tableCount.value = tables.length
    rowCount.value = tables.reduce((sum, table) => sum + (Number(table.rowCount) || 0), 0)
  }
  loading.value = false
}

watch(() => [props.active, props.appId], ([active]) => {
  if (active) void load()
}, { immediate: true })

/** 柱状图:高度按当期最大值归一,最低 6% 保证「0 也有底座」 */
function barHeight(value) {
  const ratio = (Number(value) || 0) / maxPv.value
  return Math.max(6, Math.round(ratio * 100)) + '%'
}

function dayLabel(date) {
  const text = String(date || '')
  return text.length >= 10 ? text.slice(5) : text
}

function shortNumber(value) {
  const num = Number(value) || 0
  if (num >= 10000) return (num / 10000).toFixed(1) + '万'
  return String(num)
}

function refresh() {
  void load()
  toast('已刷新')
}
</script>

<template>
  <div class="app-an">
    <header class="app-an__head">
      <span class="app-an__title">分析</span>
      <button type="button" class="app-an__ghost" :disabled="loading" title="重新统计" @click="refresh">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" :class="{ 'is-spinning': loading }">
          <path d="M20 11a8 8 0 1 0-2.34 6M20 5v6h-6"/>
        </svg>
        <span>刷新</span>
      </button>
    </header>

    <div class="app-an__body">
      <p v-if="errorText" class="app-an__error">{{ errorText }}</p>

      <!-- 访问 -->
      <section class="app-an__card">
        <header class="app-an__card-head">
          <span class="app-an__card-title">访问</span>
          <span class="app-an__card-sub">近 {{ visits?.range || 7 }} 天</span>
        </header>
        <div class="app-an__metrics">
          <div class="app-an__metric">
            <strong>{{ shortNumber(today.pv) }}</strong>
            <span>今日访问</span>
          </div>
          <div class="app-an__metric">
            <strong>{{ shortNumber(today.uv) }}</strong>
            <span>今日访客</span>
          </div>
          <div class="app-an__metric">
            <strong>{{ shortNumber(totalPv) }}</strong>
            <span>窗口内总访问</span>
          </div>
        </div>
        <div v-if="series.length" class="app-an__chart" role="img" aria-label="近七天访问趋势">
          <div v-for="item in series" :key="item.date" class="app-an__bar" :title="`${item.date} · ${item.pv} 次访问 / ${item.uv} 位访客`">
            <span class="app-an__bar-fill" :style="{ height: barHeight(item.pv) }"></span>
            <span class="app-an__bar-label">{{ dayLabel(item.date) }}</span>
          </div>
        </div>
        <p class="app-an__note">
          只统计页面访问(预览页与公网发布页),不含静态资源与应用的数据接口调用。
        </p>
      </section>

      <!-- 助手用量 -->
      <section class="app-an__card">
        <header class="app-an__card-head">
          <span class="app-an__card-title">助手用量</span>
          <span class="app-an__card-sub">近 {{ assistant?.range || 30 }} 天</span>
        </header>
        <div v-if="assistant && assistant.enabled" class="app-an__metrics">
          <div class="app-an__metric">
            <strong>{{ shortNumber(assistant.calls) }}</strong>
            <span>对话轮次</span>
          </div>
          <div class="app-an__metric">
            <strong>{{ shortNumber(assistant.tokens) }}</strong>
            <span>token 用量</span>
          </div>
        </div>
        <p v-else class="app-an__note">这个应用还没有助手(存量应用不会自动补)。</p>
        <p v-if="assistant && assistant.enabled" class="app-an__note">
          所有使用者共用同一个助手,这里是归属人视角的总量。
        </p>
      </section>

      <!-- 数据 -->
      <section class="app-an__card app-an__card--link" role="button" tabindex="0" @click="emit('open-data')" @keyup.enter="emit('open-data')">
        <header class="app-an__card-head">
          <span class="app-an__card-title">数据</span>
          <span class="app-an__card-sub">{{ tableCount }} 张表 · {{ rowCount }} 行</span>
          <span class="app-an__chev" aria-hidden="true">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
              <path d="M9 5l7 7-7 7"/>
            </svg>
          </span>
        </header>
        <p class="app-an__note">查看智能体建的表与其中的行数据</p>
      </section>
    </div>
  </div>
</template>

<style scoped lang="scss">
.app-an {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  background: var(--bg-elevated, #ffffff);
}

.app-an__head {
  flex: none;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 10px 12px;
  border-bottom: 1px solid var(--ai-border-2, rgba(30, 64, 175, 0.12));
}

.app-an__title { flex: 1; font-size: 12px; font-weight: 600; color: var(--ai-text, #0f172a); }

.app-an__ghost {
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
  &:disabled { opacity: 0.55; cursor: default; }
}

.app-an__body {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 12px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.app-an__card {
  border: 1px solid var(--ai-border-2, rgba(30, 64, 175, 0.12));
  border-radius: 12px;
  padding: 12px;
  background: var(--ai-sheet-bg, #ffffff);
  transition: border-color 140ms var(--ease-out, ease-out), background-color 140ms var(--ease-out, ease-out);

  &--link {
    cursor: pointer;

    &:hover {
      border-color: var(--accent-border, rgba(37, 99, 235, 0.28));
      background: var(--accent-weak, rgba(37, 99, 235, 0.06));
    }
  }
}

.app-an__card-head {
  display: flex;
  align-items: baseline;
  gap: 8px;
  margin-bottom: 10px;
}

.app-an__card-title { font-size: 12px; font-weight: 600; color: var(--ai-text, #0f172a); }
.app-an__card-sub { font-size: 10.5px; color: var(--ai-text3, #94a3b8); }
.app-an__chev { margin-left: auto; display: inline-flex; color: var(--ai-text3, #94a3b8); svg { width: 13px; height: 13px; } }

.app-an__metrics {
  display: flex;
  gap: 8px;
}

.app-an__metric {
  flex: 1;
  min-width: 0;
  padding: 8px 10px;
  border-radius: 10px;
  background: var(--ai-card-off, #f7faff);

  strong {
    display: block;
    font-size: 18px;
    font-weight: 600;
    line-height: 1.25;
    color: var(--ai-text, #0f172a);
    font-variant-numeric: tabular-nums;
  }

  span { display: block; margin-top: 2px; font-size: 10.5px; color: var(--ai-text3, #94a3b8); }
}

.app-an__chart {
  display: flex;
  align-items: flex-end;
  gap: 6px;
  height: 84px;
  margin-top: 12px;
  padding-top: 4px;
}

.app-an__bar {
  flex: 1;
  min-width: 0;
  height: 100%;
  display: flex;
  flex-direction: column;
  justify-content: flex-end;
  align-items: center;
  gap: 4px;
}

.app-an__bar-fill {
  width: 100%;
  max-width: 28px;
  border-radius: 5px 5px 3px 3px;
  background: linear-gradient(180deg, var(--accent, #2563eb) 0%, color-mix(in srgb, var(--accent, #2563eb) 55%, transparent) 100%);
  min-height: 4px;
  transition: height 240ms var(--ease-out, ease-out);
}

.app-an__bar-label { font-size: 9.5px; color: var(--ai-text3, #94a3b8); font-variant-numeric: tabular-nums; }

.app-an__note {
  margin: 10px 0 0;
  font-size: 10.5px;
  line-height: 1.7;
  color: var(--ai-text3, #94a3b8);
  text-wrap: pretty;
}

.app-an__error {
  margin: 0;
  padding: 10px 12px;
  border-radius: 10px;
  background: var(--danger-weak, rgba(220, 38, 38, 0.08));
  font-size: 11.5px;
  color: var(--danger-text, #b91c1c);
}

.is-spinning { animation: app-an-spin 0.9s linear infinite; }

@keyframes app-an-spin {
  to { transform: rotate(360deg); }
}
</style>
