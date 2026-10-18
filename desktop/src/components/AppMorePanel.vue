<script setup>
import { computed, ref, watch } from 'vue'
import { getAppStats, listAppDataTables } from '../api/app'
import AppAnalyticsPanel from './AppAnalyticsPanel.vue'
import AppDataPanel from './AppDataPanel.vue'
import AppFilesPanel from './AppFilesPanel.vue'

/**
 * 「更多」面:左边菜单 + 右边内容(对齐 Lovable 的 Cloud/More 形态)。
 *
 * <p>菜单只放**我们真有能力**的三项:
 * <ul>
 *   <li>概览:把数据 / 访问 / 发布汇总成卡片,带数字,点卡片进详情;</li>
 *   <li>数据:表与行(只读);</li>
 *   <li>分析:访问量与助手用量。</li>
 * </ul>
 * Lovable 里的用户 / 贮存 / 邮件 / 秘密 / 定时任务 / 边缘函数 / SQL 编辑器 / 日志,
 * 我们都没有对应能力,加进来就是空壳 —— 宁愿少,也不要一堆点了没反应的菜单。
 */
const props = defineProps({
  appId: { type: [Number, String], default: null },
  active: { type: Boolean, default: false },
  /** 发布信息(来自预览面板的 openApp 之后),概览卡片里显示域名与状态 */
  publishRecord: { type: Object, default: null },
  appName: { type: String, default: '' }
})

const emit = defineEmits(['open-publish'])

const SECTION = {
  overview: 'overview',
  data: 'data',
  analytics: 'analytics',
  files: 'files'
}

const section = ref(SECTION.overview)

const NAV = [
  { key: SECTION.overview, label: '概览', hint: '汇总' },
  { key: SECTION.data, label: '数据', hint: '表与行' },
  { key: SECTION.analytics, label: '分析', hint: '访问与用量' },
  { key: SECTION.files, label: '文件', hint: '源码' }
]

const loading = ref(false)
const stats = ref(null)
const tables = ref([])

const today = computed(() => stats.value?.visits?.today || { pv: 0, uv: 0 })
const totalPv = computed(() => Number(stats.value?.visits?.totalPv || 0))
const assistant = computed(() => stats.value?.assistant || null)
const rowTotal = computed(() => tables.value.reduce((sum, table) => sum + (Number(table.rowCount) || 0), 0))
const topTables = computed(() => tables.value.slice(0, 3))

async function loadOverview() {
  if (!props.appId) return
  loading.value = true
  const [statsResult, tableResult] = await Promise.allSettled([
    getAppStats(props.appId, { days: 7, usageDays: 30 }),
    listAppDataTables(props.appId)
  ])
  stats.value = statsResult.status === 'fulfilled' ? (statsResult.value?.data || null) : null
  tables.value = tableResult.status === 'fulfilled'
    ? (tableResult.value?.data?.tables || [])
    : []
  loading.value = false
}

watch(() => [props.active, props.appId], ([active]) => {
  if (!active) return
  section.value = SECTION.overview
  void loadOverview()
}, { immediate: true })

// 回到概览时刷新一次,避免停在旧数字上
watch(section, value => {
  if (value === SECTION.overview) void loadOverview()
})

function go(key) {
  section.value = key
}

function shortNumber(value) {
  const num = Number(value) || 0
  if (num >= 10000) return (num / 10000).toFixed(1) + '万'
  return String(num)
}
</script>

<template>
  <div class="app-more">
    <!-- 左菜单 -->
    <nav class="app-more__nav" aria-label="应用更多">
      <button
        v-for="item in NAV"
        :key="item.key"
        type="button"
        class="app-more__nav-item"
        :class="{ 'is-on': section === item.key }"
        :aria-current="section === item.key ? 'page' : undefined"
        :title="item.label + ' · ' + item.hint"
        @click="go(item.key)"
      >
        <span class="app-more__nav-icon" aria-hidden="true">
          <svg v-if="item.key === 'overview'" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
            <rect x="3" y="4" width="7" height="7" rx="1.5"/><rect x="14" y="4" width="7" height="7" rx="1.5"/>
            <rect x="3" y="15" width="7" height="5" rx="1.5"/><rect x="14" y="15" width="7" height="5" rx="1.5"/>
          </svg>
          <svg v-else-if="item.key === 'data'" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
            <ellipse cx="12" cy="6" rx="8" ry="3"/><path d="M4 6v6c0 1.7 3.6 3 8 3s8-1.3 8-3V6"/>
            <path d="M4 12v6c0 1.7 3.6 3 8 3s8-1.3 8-3v-6"/>
          </svg>
          <svg v-else-if="item.key === 'analytics'" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
            <path d="M4 19V5"/><path d="M4 19h16"/><path d="M8 15l3-4 3 2 4-6"/>
          </svg>
          <svg v-else viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
            <path d="M14 3H7a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V8z"/><path d="M14 3v5h5"/>
          </svg>
        </span>
        <span class="app-more__nav-label">{{ item.label }}</span>
      </button>
    </nav>

    <!-- 右内容 -->
    <div class="app-more__content">
      <template v-if="section === SECTION.overview">
        <div class="app-overview">
          <header class="app-overview__head">
            <span class="app-overview__title">概览</span>
            <span v-if="appName" class="app-overview__sub">{{ appName }}</span>
          </header>

          <!-- 数据 -->
          <section class="app-overview__card app-overview__card--link" role="button" tabindex="0" @click="go(SECTION.data)" @keyup.enter="go(SECTION.data)">
            <header class="app-overview__card-head">
              <span class="app-overview__card-title">数据</span>
              <span class="app-overview__card-sub">{{ tables.length }} 张表 · {{ rowTotal }} 行</span>
              <span class="app-overview__chev" aria-hidden="true">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M9 5l7 7-7 7"/></svg>
              </span>
            </header>
            <div v-if="topTables.length" class="app-overview__rows">
              <span v-for="table in topTables" :key="table.name" class="app-overview__row">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                  <rect x="3" y="5" width="18" height="14" rx="2"/><path d="M3 10h18M9 10v9"/>
                </svg>
                <em>{{ table.name }}</em>
                <b>{{ table.rowCount }} 行</b>
              </span>
            </div>
            <p v-else class="app-overview__empty">{{ loading ? '正在读取…' : '还没有数据表,让智能体建一张试试' }}</p>
          </section>

          <!-- 分析 -->
          <section class="app-overview__card app-overview__card--link" role="button" tabindex="0" @click="go(SECTION.analytics)" @keyup.enter="go(SECTION.analytics)">
            <header class="app-overview__card-head">
              <span class="app-overview__card-title">分析</span>
              <span class="app-overview__card-sub">近 7 天</span>
              <span class="app-overview__chev" aria-hidden="true">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M9 5l7 7-7 7"/></svg>
              </span>
            </header>
            <div class="app-overview__metrics">
              <div><strong>{{ shortNumber(today.pv) }}</strong><span>今日访问</span></div>
              <div><strong>{{ shortNumber(today.uv) }}</strong><span>今日访客</span></div>
              <div><strong>{{ shortNumber(totalPv) }}</strong><span>7 天总访问</span></div>
              <div v-if="assistant && assistant.enabled"><strong>{{ shortNumber(assistant.calls) }}</strong><span>助手轮次</span></div>
            </div>
          </section>

          <!-- 文件 -->
          <section class="app-overview__card app-overview__card--link" role="button" tabindex="0" @click="go(SECTION.files)" @keyup.enter="go(SECTION.files)">
            <header class="app-overview__card-head">
              <span class="app-overview__card-title">文件</span>
              <span class="app-overview__card-sub">源码</span>
              <span class="app-overview__chev" aria-hidden="true">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M9 5l7 7-7 7"/></svg>
              </span>
            </header>
            <p class="app-overview__note">看看智能体到底写了什么(src / public / 配置)。只读 —— 要改就跟助手说。</p>
          </section>

          <!-- 发布 -->
          <section class="app-overview__card app-overview__card--link" role="button" tabindex="0" @click="emit('open-publish')" @keyup.enter="emit('open-publish')">
            <header class="app-overview__card-head">
              <span class="app-overview__card-title">发布</span>
              <span class="app-overview__card-sub">{{ publishRecord ? '已发布' : '未发布' }}</span>
              <span class="app-overview__chev" aria-hidden="true">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M9 5l7 7-7 7"/></svg>
              </span>
            </header>
            <p class="app-overview__link">{{ publishRecord?.entryUrl || '把这个应用发布成一个公网 HTTPS 站点' }}</p>
            <p class="app-overview__note">
              公网站点是匿名静态页:谁都能打开,但没有登录身份、也没有助手。要带助手分享,用发布弹层里的内部协作链接。
            </p>
          </section>
        </div>
      </template>

      <AppDataPanel
        v-else-if="section === SECTION.data"
        :app-id="appId"
        :active="active && section === SECTION.data"
      />

      <AppAnalyticsPanel
        v-else-if="section === SECTION.analytics"
        :app-id="appId"
        :active="active && section === SECTION.analytics"
        @open-data="go(SECTION.data)"
      />

      <AppFilesPanel
        v-else
        :app-id="appId"
        :active="active && section === SECTION.files"
      />
    </div>
  </div>
</template>

<style scoped lang="scss">
.app-more {
  flex: 1;
  min-height: 0;
  display: flex;
  background: var(--bg-elevated, #ffffff);
}

/* 左菜单:窄的时候只留图标(容器查询跟着拖拽宽度走,不跟视口) */
.app-more__nav {
  flex: none;
  width: 118px;
  padding: 8px 6px;
  display: flex;
  flex-direction: column;
  gap: 2px;
  border-right: 1px solid var(--ai-border-2, rgba(30, 64, 175, 0.12));
  background: var(--ai-card-off, #f7faff);
}

.app-more__nav-item {
  display: flex;
  align-items: center;
  gap: 8px;
  height: 30px;
  padding: 0 9px;
  border: none;
  border-radius: 8px;
  background: transparent;
  font-size: 11.5px;
  color: var(--ai-text2, #475569);
  text-align: left;
  cursor: pointer;
  transition:
    background-color 140ms var(--ease-out, ease-out),
    color 140ms var(--ease-out, ease-out);

  &:hover { background: var(--ai-hover, rgba(37, 99, 235, 0.06)); }

  &.is-on {
    background: var(--ai-sheet-bg, #ffffff);
    color: var(--accent, #2563eb);
    box-shadow: 0 1px 2px rgba(15, 23, 42, 0.06);
  }

  &:focus-visible {
    outline: 2px solid var(--accent, #2563eb);
    outline-offset: 1px;
  }
}

.app-more__nav-icon {
  flex: none;
  display: inline-flex;
  svg { width: 14px; height: 14px; }
}

.app-more__nav-label {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.app-more__content {
  flex: 1;
  min-width: 0;
  min-height: 0;
  display: flex;
  flex-direction: column;
}

/* 面板窄(<520)时收起菜单文字;极窄(<420)时菜单缩成图标条 */
@container (max-width: 520px) {
  .app-more__nav { width: 96px; }
}

@container (max-width: 430px) {
  .app-more__nav { width: 48px; padding: 8px 4px; align-items: center; }
  .app-more__nav-item { width: 36px; justify-content: center; padding: 0; }
  .app-more__nav-label { display: none; }
}

/* ---------- 概览 ---------- */
.app-overview {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 12px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.app-overview__head { display: flex; align-items: baseline; gap: 8px; padding: 2px 2px 4px; }
.app-overview__title { font-size: 12.5px; font-weight: 600; color: var(--ai-text, #0f172a); }
.app-overview__sub {
  font-size: 10.5px;
  color: var(--ai-text3, #94a3b8);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.app-overview__card {
  border: 1px solid var(--ai-border-2, rgba(30, 64, 175, 0.12));
  border-radius: 12px;
  padding: 12px;
  background: var(--ai-sheet-bg, #ffffff);
  transition:
    border-color 140ms var(--ease-out, ease-out),
    background-color 140ms var(--ease-out, ease-out),
    box-shadow 140ms var(--ease-out, ease-out);

  &--link {
    cursor: pointer;

    &:hover {
      border-color: var(--accent-border, rgba(37, 99, 235, 0.28));
      background: var(--accent-weak, rgba(37, 99, 235, 0.05));
      box-shadow: 0 2px 10px rgba(37, 99, 235, 0.08);
    }
  }
}

.app-overview__card-head { display: flex; align-items: baseline; gap: 8px; margin-bottom: 8px; }
.app-overview__card-title { font-size: 12px; font-weight: 600; color: var(--ai-text, #0f172a); }
.app-overview__card-sub { font-size: 10.5px; color: var(--ai-text3, #94a3b8); }
.app-overview__chev { margin-left: auto; display: inline-flex; color: var(--ai-text3, #94a3b8); svg { width: 13px; height: 13px; } }

.app-overview__rows { display: flex; flex-direction: column; gap: 4px; }

.app-overview__row {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 6px 8px;
  border-radius: 8px;
  background: var(--ai-card-off, #f7faff);
  font-size: 11.5px;
  color: var(--ai-text2, #475569);

  svg { width: 13px; height: 13px; flex: none; color: var(--accent, #2563eb); }

  em {
    flex: 1;
    min-width: 0;
    font-style: normal;
    font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  b { flex: none; font-weight: 500; color: var(--ai-text3, #94a3b8); }
}

.app-overview__metrics {
  display: flex;
  gap: 6px;
  flex-wrap: wrap;

  div {
    flex: 1;
    min-width: 64px;
    padding: 7px 9px;
    border-radius: 10px;
    background: var(--ai-card-off, #f7faff);
  }

  strong {
    display: block;
    font-size: 16px;
    font-weight: 600;
    line-height: 1.25;
    color: var(--ai-text, #0f172a);
    font-variant-numeric: tabular-nums;
  }

  span { display: block; margin-top: 2px; font-size: 10px; color: var(--ai-text3, #94a3b8); }
}

.app-overview__link {
  margin: 0;
  font-size: 11px;
  color: var(--accent, #2563eb);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.app-overview__note,
.app-overview__empty {
  margin: 6px 0 0;
  font-size: 10.5px;
  line-height: 1.7;
  color: var(--ai-text3, #94a3b8);
  text-wrap: pretty;
}
</style>
