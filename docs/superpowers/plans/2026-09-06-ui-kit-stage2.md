# UI 组件库实施计划(阶段 2:创建 agenthub-ui,蓝本抽取与分叉合并)

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 建立独立仓库 `agenthub-cloud/agenthub-ui`，以 desktop 的 `chat-ui/`(29 文件)+基础组件(4)+会话/工作区组件(4)为蓝本抽取为 `@agenthub-cloud/ui` 原子组件库，按三方差异决策表合并 4 个分叉文件与 ruoyi-ui 独有件(TracePanel/ChatHeader)，建 playground，发布 v0.1.0。

**Architecture:** 组件**保真抽取**——SFC 保持 JS(`<script setup>`)不转 TS（7000 行转写风险大于收益，TS 化留后续）；基础设施(装配/index/主题)用 TS；样式沿用 SFC 内 `@use '.../ai-tokens.scss' as *` 相对路径（改指包内）；令牌收进 `.ah-scope` 作用域；props 类型来自 `@agenthub-cloud/chat`（peerDependency）。规格见 `docs/superpowers/specs/2026-09-06-ui-kit-design.md`。

**Tech Stack:** Vue 3 SFC、vite lib mode + @vitejs/plugin-vue、sass、vitest(+@vue/test-utils)、GitHub Packages 私有发布。

**来源对照(蓝本):** `/Users/zhanglinlin/IdeaProjects/agent/desktop/src/`（chat-ui/、components/、utils/ai-palette.js、stores/theme.js）；分叉参照 `extension/src/` 与 `ruoyi-ui/src/views/ai/chat/components/`。

---

## 三方差异决策表(本计划的研究结论,合并任务的执行依据)

| 文件 | desktop | extension | ruoyi-ui | 决策 |
| --- | --- | --- | --- | --- |
| ChatWelcome | 338 行 | 355 行 | 同族漂移 | **逻辑骨架逐字相同**(brandName/greetingPrefix 等一致)；差异=模板视觉:extension 多「智能体徽标」区块。→ desktop 版为基座，徽标区块并入为可选区块(prop `showAgentBadge`,默认 false,extension 开)；欢迎语/prompt 卡逐字取 desktop |
| ContextMeter | 404 行 | 447 行(差 73) | 578 行(增强) | → desktop 基座 + extension/ruoyi-ui 差异逐条过:布局适配类转 prop,数据增强类(ruoyi 的刻度口径)合入;实施时产出逐条清单附 PR 描述 |
| MessageInput | 1548 行 | 1660 行(差 132) | 532 行(旧) | **结构清单几乎一致**(函数/props/emits 仅 extension 多 `streamingLabel`)；132 行差=侧边栏模板/样式微调 → desktop 基座 + streamingLabel 并入 + 模板差异逐条过;ruoyi 版功能是子集,不采用 |
| ChatTimeline | 292 行(仅 desktop 有) | 无(extension ChatView 内联) | 324 行(差 160) | → desktop 版进库;ruoyi 版差异实施时逐条过,增强合入 |
| SessionSidebar | 1289 行 | 1498 行(差 1063) | 独立实现 | 接口级分叉:desktop 独有 emits `settings/open-files/open-kb/open-resources`;extension 独有项目菜单弹层 + resize/scroll。→ **desktop 为基座** + extension 的项目菜单弹层合入 + 桌面入口区块 prop 化(`showAppEntries`,默认 true);extension/ruoyi 传 false |
| AuthHeroBackdrop | 377 行 | 327 行(差 122) | — | 视觉渐变差异 → 实施时逐条过,取并集 prop `variant` |
| ProjectDialog | 127 行 | 127 行(差 16) | — | 差异极小,逐条过 |
| TracePanel | — | — | 445 行(ruoyi 独有) | **合入**(chat SDK 类型适配),三端都能按需启用 |
| ChatHeader | — | — | 115 行(ruoyi 独有) | **合入**(同上) |
| 其余 24 个 chat-ui 文件 | 零差异 | 零差异 | 同族漂移 | **desktop 版逐字抽取**(仅改 import 路径) |

---

### Task 1: 仓库脚手架与发布链路

**Files:** Create: `agenthub-ui/` 新仓（package.json / vite.config.js / vitest.config / .npmrc / .gitignore / LICENSE / README / .github/workflows/{release,ci}.yml / src/index.js + index.d.ts）

- [ ] **Step 1: 建仓**

```bash
mkdir -p /Users/zhanglinlin/IdeaProjects/agenthub-ui && cd /Users/zhanglinlin/IdeaProjects/agenthub-ui && git init -b main
```

- [ ] **Step 2: `package.json`**

```json
{
  "name": "@agenthub-cloud/ui",
  "version": "0.1.0",
  "description": "AgentHub 聊天 UI 原子组件库:三端共用的聊天表面/会话/工作区组件与设计令牌",
  "type": "module",
  "license": "MIT",
  "main": "./dist/index.js",
  "types": "./dist/index.d.ts",
  "exports": {
    ".": { "types": "./dist/index.d.ts", "default": "./dist/index.js" },
    "./tokens.scss": "./dist/tokens/ai-tokens.scss",
    "./theme.css": "./dist/theme.css"
  },
  "files": ["dist"],
  "sideEffects": ["**/*.css", "**/*.scss"],
  "scripts": {
    "dev": "vite",
    "build": "vite build && npm run build:css",
    "build:css": "sass src/tokens/ah-scope.scss dist/theme.css --no-source-map",
    "test": "vitest run",
    "typecheck": "vue-tsc --noEmit",
    "prepublishOnly": "npm run test && npm run build"
  },
  "peerDependencies": { "vue": "^3.0.0", "@agenthub-cloud/chat": ">=0.1.0" },
  "peerDependenciesMeta": { "vue": { "optional": false } },
  "devDependencies": {
    "@agenthub-cloud/chat": "^0.1.0",
    "@vitejs/plugin-vue": "^5.0.0",
    "sass": "^1.77.0",
    "typescript": "^5.5.0",
    "vite": "^5.4.0",
    "vitest": "^2.0.0",
    "vue": "^3.4.0",
    "vue-tsc": "^2.0.0"
  }
}
```

（注意 `sass` 需要能编译组件内 `@use ... as *`；库构建时 SFC 的 scoped SCSS 随 vite 编译进产物 CSS。）

- [ ] **Step 3: `vite.config.js`**——lib mode：`build.lib.entry: 'src/index.js'`、external `['vue', '@agenthub-cloud/chat']`、`plugins: [vue()]`、`css.preprocessorOptions.scss.silenceDeprecations: ['legacy-js-api']`（同 desktop）；`build.rollupOptions.output.preserveModules: false`。playground 入口 `playground/index.html` 不进 lib 构建（`build.rollupOptions.input` 只指 lib entry）。
- [ ] **Step 4: `.npmrc`**（scope 两行，同 chat-sdk 消费端配置）、`.gitignore`（node_modules/dist）、LICENSE(MIT, Copyright 2026 AgentHub)、README(包名/简介/协议文档指向主仓/CONSUMERS 链接)。
- [ ] **Step 5: workflows**——从 chat-sdk 仓复制 `release.yml`/`ci.yml`，改包名与 scope（`scope: '@agenthub-cloud'`）；ci 跑 `typecheck+test+build`。
- [ ] **Step 6: `npm install` → 建空 `src/index.js`（barrel，后续任务填充）→ 首提交 → `gh repo create agenthub-cloud/agenthub-ui --public --source=. --push`（沿 chat-sdk 先例，公开仓+私有包）。**

---

### Task 2: 设计令牌与主题原子

**Files:** Create: `src/tokens/ai-tokens.scss` `src/tokens/ah-scope.scss` `src/theme/useTheme.js` `src/theme/ai-palette.js`；Test: `test/theme/ai-palette.test.ts`

- [ ] **Step 1: `src/tokens/ai-tokens.scss`**——desktop `src/chat-ui/ai-tokens.scss` 逐字拷贝（61 行，三端零差异）。
- [ ] **Step 2: `src/tokens/ah-scope.scss`**——`.ah-scope { @import './ai-tokens.scss'; }` 形态的**作用域包装**：把通用名变量(`--accent/--ok/--warn/--danger/--ai-*`)定义收进根类,并 `:root` 级提供 `data-theme` 切换的默认值(与 desktop `stores/theme.js` 的 applyThemeClass 行为一致——dark 类挂在宿主 root 上,变量随 `.ah-scope` 内的 `[data-theme]` 选择器切换)。宿主在聊天容器上加 `class="ah-scope"` 即完成隔离。
- [ ] **Step 3: `src/theme/ai-palette.js`**——desktop `src/utils/ai-palette.js` 逐字拷贝（纯函数,THEME_COUNT/colorOf 等）+ `test/theme/ai-palette.test.ts`（同一字符串稳定同色/8 组主题遍历）。
- [ ] **Step 4: `src/theme/useTheme.js`**——desktop `stores/theme.js` 移植为 **pinia-free composable**(模块级单例状态,`mode/isDark/setMode/initTheme`),localStorage key `agenthub_ui_theme`,matchMedia 监听与 `applyThemeClass`(root 加 `dark` + `data-theme`)逐字保留;头注释注明与 desktop store 的差异(去 pinia 化)与同步义务。
- [ ] **Step 5: vitest 绿 + `git commit -m "feat(theme): 设计令牌(.ah-scope 作用域)与主题/配色原子"`。**

---

### Task 3: chat-ui 零分叉文件逐字抽取（24 文件）

**Files:** Create: `src/chat-ui/components/*` 与 `src/chat-ui/composables/*`（对照 desktop 清单，除 ChatWelcome/ContextMeter/MessageInput/ChatTimeline 外全部）;Test: 冒烟挂载 2-3 个纯展示组件

- [ ] **Step 1: 逐文件拷贝**：ChatBody/ChatMessage/CitationPreviewDialog/CitationsView/MarkdownContent/ProcessNode/ThinkingNode/TurnChangesSummary/ToolAudios/ToolImages/ToolVideos/steps 全家(_step.scss/AgentStep/KbChunksView/ReasoningStep/SummaryStep/ToolIcon/ToolStep) + composables 全家(useScroll/useStepDisplay/useToolImages/useToolVideos/useToolAudios/workspaceChanges)。**逐字保留**,仅两类机械替换:①`@use '../ai-tokens.scss' as *;` → `@use '../../tokens/ai-tokens.scss' as *;`(按目录层级算准相对路径);②`import { ... } from '../../chat/types'` → `from '@agenthub-cloud/chat'`(逐文件核对符号在 SDK 导出面里)。
- [ ] **Step 2: 抽取核对门禁**:对每个文件跑 `diff <(sed 's|ai-tokens|…|' 抽取版) 原版` 类目检——除 import 路径外逐字节一致;组件内如有对 desktop 特有模块(assets logo/store)的引用,单列报告(预计没有,chat-ui 是自包含族)。
- [ ] **Step 3: vitest 冒烟**:挂载 MarkdownContent/ToolIcon/KbChunksView(纯展示,喂最小 props)不断言渲染细节只断言不抛错 → `git commit -m "feat(chat-ui): 聊天表面原子逐字抽取(24 文件,desktop 蓝本)"`。

---

### Task 4: 分叉文件合并(决策表执行)

**Files:** Create: `src/chat-ui/components/{ChatWelcome,ContextMeter,MessageInput,ChatTimeline}.vue` `src/chat-ui/components/TracePanel.vue` `src/chat-ui/components/ChatHeader.vue`；Docs: `docs/divergence-log.md`（逐条差异的取舍记录）

- [ ] **Step 1: ChatWelcome**——desktop 基座 + extension 徽标区块(`showAgentBadge` prop,默认 false)。
- [ ] **Step 2: MessageInput**——desktop 基座 + extension 的 `streamingLabel` 并入 + 132 行差异逐条过(每条记录:采用哪侧/为什么)。**合完必须两端场景都能渲染**(playground 用两种容器宽度)。
- [ ] **Step 3: ContextMeter**——desktop 基座,extension 73 行差与 ruoyi 增强逐条过,数据口径增强合入。
- [ ] **Step 4: ChatTimeline**——desktop 版 + ruoyi 版 160 行差逐条过。
- [ ] **Step 5: TracePanel/ChatHeader**——ruoyi 版拷入,import 改 SDK;TracePanel 的数据源若耦合 ruoyi 的 api 层,把数据改为 props 注入(组件只渲染)。
- [ ] **Step 6: `docs/divergence-log.md`** 记录每条取舍 → vitest 绿 → `git commit -m "feat(chat-ui): 分叉合并(ChatWelcome/ContextMeter/MessageInput/ChatTimeline)与 ruoyi 独有件(TracePanel/ChatHeader)"`。

---

### Task 5: 基础与会话/工作区组件

**Files:** Create: `src/components/{AppConfirm,AppToast,AppPageLoader,AuthHeroBackdrop,ProjectDialog,WorkspaceDrawer,WorkspacePreviewModal,SessionSidebar}.vue`

- [ ] **Step 1: AppConfirm/AppToast/AppPageLoader**——desktop 版拷贝(AppConfirm 差 9 行取 desktop,报告记录);AppToast 依赖的 toast 状态管理若在 `utils/confirm.js`,一并抽为 `src/composables/useConfirm.js`(模块级单例,与 desktop `utils/confirm.js` 逐字对齐)。
- [ ] **Step 2: AuthHeroBackdrop/ProjectDialog/WorkspaceDrawer/WorkspacePreviewModal**——desktop 版拷贝,差异逐条过(AuthHeroBackdrop 122 行、ProjectDialog 16 行)。
- [ ] **Step 3: SessionSidebar 合并**(决策表最大项)——desktop 基座 + extension 项目菜单弹层合入 + `showAppEntries` prop 控制桌面入口区块(settings/open-files/open-kb/open-resources 四个 emit 随区块隐藏);extension 的 resize/scroll 透传保留。
- [ ] **Step 4: vitest 绿 + divergence-log 补记 → `git commit -m "feat(components): 基础与 会话/工作区 原子(SessionSidebar 按决策表合并)"`。**

---

### Task 6: barrel、playground 与发布

**Files:** Modify: `src/index.js`/`index.d.ts`；Create: `playground/`（index.html + main.js + App.vue,每原子一页 + mock engine 数据）

- [ ] **Step 1: barrel**——导出全部原子(`export { default as ChatMessage } from './chat-ui/components/ChatMessage.vue'` 形态)+ theme/palette + tokens 路径说明;`index.d.ts` 手写宽松类型(每个组件 `DefineComponent`)。
- [ ] **Step 2: playground**——vite dev 入口(`vite.config` 加第二个配置或 `playground/` 独立根,dev 脚本指向它);mock engine:静态 `EngineState` 样例(多轮/工具/agent 嵌套/引用/富媒体)+ ChatSurface 场景页 + 主题切换按钮 + `.ah-scope` 包裹示例;**每个原子至少一页**。
- [ ] **Step 3: `npm run build` + `npm pack --dry-run`(产物=dist,无 src 泄漏) → 提交。**
- [ ] **Step 4: 发 v0.1.0**：`git tag v0.1.0 && git push origin main --tags` → Actions 发布 → 验证:`npm view @agenthub-cloud/ui versions --registry=https://npm.pkg.github.com`。

---

## Self-Review 记录

1. **规格覆盖**:UI-kit 规格 §4(仓库/vite lib/playground/发布)→ Task 1/6;§5 原子清单全部 → Task 2-5(24 零分叉+4 分叉合并+2 ruoyi 带入+基础 4+会话工作区 4+令牌主题);§6 决策表 → 内嵌上表+Task 4/5 的 divergence-log;§8 playground 视觉基线 → Task 6。
2. **占位符**:决策表给出结论;「逐条过」类步骤要求产出 divergence-log.md 记录(可审计,非空话);新代码(vite config/package.json/theme)全量给出。
3. **一致性**:组件 JS 保真抽取 ↔ package.json 无 typescript 强制(typecheck 只覆盖 TS 基础设施,vue-tsc 对 .js 不报);peerDeps(chat) ↔ Task 3 的 import 切换;exports 的 `./theme.css` ↔ Task 2 的 build:css 产物。
