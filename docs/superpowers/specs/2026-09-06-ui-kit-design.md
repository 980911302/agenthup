# AgentHub UI Kit 设计文档

> 日期:2026-09-06
> 状态:阶段 2 已落地(组件库 v0.1.0 已发布,30 条差异决策记录见 agenthub-ui 仓 docs/divergence-log.md);阶段 3-5(desktop/extension/ruoyi 接入)待实施
> 前置:聊天协议 SDK 已发布(`@agenthub-cloud/chat@0.1.0`,GitHub Packages 私有),规格见 `2026-09-05-chat-sdk-design.md`
> 用户原话锚点:「三套弄成一套标准」「功能(不含 UI)最完善的是插件,UI 最完善的是 desktop,把里面的 UI 拆成组件」

## 1. 背景与现状

三个前端(desktop / extension / ruoyi-ui)的聊天 UI 是**同一族设计的三个拷贝**,分叉程度分三层:

**① `chat-ui/` 聊天表面族(29 文件)——三胞胎**

| | desktop | extension | ruoyi-ui |
| --- | --- | --- | --- |
| 位置 | `src/chat-ui/`(7001 行) | `src/chat-ui/`(6881 行) | `src/views/ai/chat/components/` |
| 与 desktop 的差异 | —(蓝本) | **26/29 文件零差异**(含 `ai-tokens.scss` 设计令牌);分叉仅 3 文件+1 缺失:ChatWelcome(321 行差)、ContextMeter(73)、MessageInput(132)、ChatTimeline 仅 desktop 有 | 同名但已实质漂移:MessageInput 1548↔532 行、MarkdownContent 281↔98、ChatMessage 533↔343;**独有**:TracePanel(445 行)、ChatHeader(115 行)、ContextMeter 增强(578 行) |

**② 基础组件**——desktop/extension 孪生(AppConfirm 差 9 行、AppToast 零差异、AuthHeroBackdrop 差 122、AppPageLoader 仅 desktop);ruoyi-ui 用 Element Plus。

**③ 会话/工作区组件**——WorkspaceDrawer(923 行)、WorkspacePreviewModal(378 行)零差异;ProjectDialog 差 16 行;**SessionSidebar 已分叉 1063 行**(desktop 长出用户菜单/设置/文件入口,extension 长出项目菜单弹层)。

**样式体系**:desktop/extension 自绘组件 + CSS 变量 + `dark`/`data-theme` 切换(无 UI 框架);令牌文件 `ai-tokens.scss` 三端零差异,但含少量通用名变量(`--accent/--ok/--warn/--danger`),嵌入 Element Plus 后台有冲突风险。ruoyi-ui 聊天族为 Element Plus + SCSS。

## 2. 目标与非目标

**目标**:

1. 新建共享组件库 `@agenthub-cloud/ui`,把三份 UI 拷贝收敛为一份**原子组件库**(用户选定粒度):三端各自保留页面壳(布局天然不同:桌面窗口/侧边栏/管理后台),一致性由原子保证。
2. 以 desktop 为 UI 蓝本;融合 extension 与 ruoyi-ui 的独有功能,组件能力成为**三端超集**(TracePanel/ChatHeader 进库后三端都能按需启用)。
3. **三端一步到位**:ruoyi-ui 聊天页换用组件库后,删除其 Element Plus 版聊天组件 19 件。
4. 原子 props 全部消费 `@agenthub-cloud/chat` 导出类型(TimelineTurn/Step/EngineState)——类型即契约。

**非目标**:

- 不做产品级大组件(ChatSurface 整面封装)——用户明确选原子粒度,页面组装留给三端。
- SettingsModal、UserFilePreviewModal、KbPanel、KnowledgeGraphViewer、FilesView/KbView/ResourceView **不进库**(仅 desktop 单端使用,留在 desktop)。
- 不改后端;不动 desktop 的 browserTools 渠道工具(逻辑层,与 UI 正交,迁移后自然保留)。
- 不统一三端的应用壳(路由/登录/权限/菜单体系各归各)。

## 3. 已确认的关键决策

| 决策点 | 结论 | 备选与否决理由 |
| --- | --- | --- |
| 统一范围 | **三端一步到位**(含 ruoyi-ui 换血删 EP 聊天族) | 「先孪生后主站」被否:用户要真·一套标准 |
| 库粒度 | **原子组件库**(中小组件,页面组装留三端) | 产品级大组件被否:用户要保留各端页面灵活性 |
| 仓库形态 | 独立仓库 `agenthub-ui`(同 chat-sdk 模式:GitHub Packages 私有发布) | 与已确立的 chat-sdk 模式一致 |
| UI 蓝本 | desktop(用户指定:UI 最完善) | extension UI 是侧边栏瘦身版 |
| 令牌隔离 | 库组件全部包在 `.ah-scope` 根类下,token 定义收在根类内 | 不逐个改名(改动面小),不污染宿主(EP 后台) |
| 类型契约 | props 吃 `@agenthub-cloud/chat` 类型,该包为 UI 库 peerDependency | 由宿主端统一安装,版本由三端 lockfile 对齐 |

## 4. 仓库与包

新仓库 `agenthub-ui`(GitHub 组织 `agenthub-cloud` 下,公开仓库+私有包,同 chat-sdk):

- **技术栈**:Vue 3 SFC + TypeScript、**vite library mode + @vitejs/plugin-vue**(SFC 需要编译,与 chat-sdk 的纯 tsc 不同)、vue-tsc 出 d.ts、vitest、SCSS(令牌沿用)。
- **产物**:ESM + d.ts;`exports` 主入口;peerDependencies:`vue ^3`、`@agenthub-cloud/chat`(类型)。
- **playground**:库内置开发页(vite dev),每个原子一页 + mock engine 状态(假 turns/事件序列),作为视觉验收基线与组件开发工作台;不发布到包产物。
- **发布**:同 chat-sdk——tag `v*` → Actions(typecheck+test+build)→ `npm publish --access restricted`(GITHUB_TOKEN)。
- **联调**:三端 `npm link`/`pnpm link` 本地软链,Vite `optimizeDeps.exclude` 预置。

## 5. 原子清单(三份拷贝 → 一份)

| 分层 | 组件(来源基准=desktop,标注例外) |
| --- | --- |
| 基础 | AppConfirm、AppToast、AppPageLoader、AuthHeroBackdrop(extension 分叉 122 行取并集) |
| 聊天表面 | ChatBody、ChatMessage、ChatTimeline、ChatWelcome(extension 分叉 321 行合并)、MessageInput(1548 行,extension 差 132 行合并)、MarkdownContent、ProcessNode、ThinkingNode、steps/(_step.scss、AgentStep、ToolStep、ReasoningStep、SummaryStep、ToolIcon、KbChunksView)、ToolImages、ToolVideos、ToolAudios、CitationsView、CitationPreviewDialog、ContextMeter(extension 差 73 行 + ruoyi-ui 增强 578 行取并集)、TurnChangesSummary、**TracePanel(ruoyi-ui 独有,带入)**、**ChatHeader(ruoyi-ui 独有,带入)** |
| composables | useScroll、useStepDisplay、useToolImages/Videos/Audios、workspaceChanges |
| 会话/工作区 | SessionSidebar(1063 行分叉:desktop 用户菜单/设置/文件入口 + extension 项目菜单弹层 → props/slots 开关)、ProjectDialog、WorkspaceDrawer、WorkspacePreviewModal |
| 令牌与主题 | `ai-tokens.scss`(收进 `.ah-scope` 作用域)、useTheme(dark/light/system)、ai-palette(确定性配色) |

**不进库**(留在 desktop):SettingsModal、UserFilePreviewModal、KbPanel、KnowledgeGraphViewer、FilesView/KbView/ResourceView。

## 6. 分叉合并原则

1. **desktop 为基准**(用户指定),逐文件三方 diff 产出**差异决策表**(实施计划第一步),每处差异标注:桌面专属→props 开关 / extension 适配→variant / ruoyi-ui 独有功能→合入超集 / 过时实现→desktop 版覆盖。
2. MessageInput(最大单件,三方 1548/1660/532 行,extension 版甚至大于 desktop)先出专项决策表再动手。
3. props 设计克制:只有真实存在端差的维度才做成 prop(如 sidebar 的 `variant: 'desktop' | 'sidepanel'`、TracePanel 默认关闭按需启用);不做继承爆炸。
4. 删除副本时机:某端全部原子换库验收通过后,同批删除其本地 `chat-ui/` 与基础组件副本——**不留双轨**。

## 7. 总顺序(与协议接入的依赖)

UI 原子 props 直接消费 `@agenthub-cloud/chat` 类型与 engine,**协议接入必须先行**:

1. **协议接入**(chat-sdk 规格的阶段 1):desktop + extension 换 `@agenthub-cloud/chat`,删 5 个协议副本;desktop 三个已知 bug(重连死锁/TDZ/首轮捎带)随 SDK 自动修复;
2. **`agenthub-ui` 仓库**:蓝本抽取 + 三方差异决策表 + 分叉合并 + playground + 发布 v0.1.0;
3. **desktop UI 接入**:换 import、删本地副本,逐组件与迁移前对照(蓝本保真验收);
4. **extension UI 接入**:换 import + 紧凑适配 + browserTools 全链路回归;
5. **ruoyi-ui 一次换血**:协议 + UI 同时接入,聊天页用原子重排,**删除 Element Plus 版聊天组件 19 件**,管理后台布局内验收。

## 8. 测试与验收

- **agenthub-ui**:vitest(composables/纯函数/ai-palette) + playground 视觉基线(每原子一页,mock engine 数据);props 类型全部来自 chat SDK 导出——类型不变即接口不破。
- **三端手工回归清单**(共通):登录→建会话→发消息流式渲染→工具步骤卡片→富媒体(图/视频/音频)→KB 引用面板→上下文刻度条→危险工具确认流→工作区抽屉/预览→会话侧栏增删改查→断线重连续传→主题切换(dark/light/system)。
- **端附加**:extension 加 browserTools 渠道工具全链路与补发幂等场景;desktop 加独有页面联动(文件/KB/设置入口);ruoyi-ui 加管理后台嵌入(样式隔离/权限按钮 v-hasPermi/TracePanel/与工作空间模块联动)。

## 9. 风险与对策

| 风险 | 对策 |
| --- | --- |
| MessageInput 1548 行最大单件且已三方分叉 | 专项差异决策表先行;合并后 playground 对照三端原截图 |
| ruoyi-ui 换血回归量最大(自有 store/权限/路由联动) | 独立验收轮;协议+UI 一次切换避免两次回归 |
| SessionSidebar 1063 行分叉的功能并集遗漏 | 差异决策表逐条过;两侧入口各配回归项 |
| 样式冲突(嵌入 Element Plus 后台) | `.ah-scope` 令牌作用域;playground 加 EP 宿主模拟页 |
| 跨仓库版本对齐(chat-ui ↔ chat-sdk) | chat SDK 为 peerDependency;semver;三端 lockfile 升级走 PR |
| npm link + Vite 缓存 | `optimizeDeps.exclude` 预置(同 chat-sdk 经验) |

## 10. 开放项

- 三方差异决策表(MessageInput/SessionSidebar/ChatWelcome 等)在实施计划阶段产出,作为蓝本抽取任务的一部分;
- ruoyi-ui 聊天页的 EP 组件删除清单(19 件)在阶段 5 落地时核对(以实际 import 图为准,可能已有增减);
- playground 是否附带基础可访问性(a11y)检查,实施时视工作量取舍。
