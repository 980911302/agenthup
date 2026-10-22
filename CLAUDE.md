# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## 项目定位

本仓库(代号 **agent-java** / 前端名 **AgentHub**)是 RuoYi-Vue 3.9.2 的深度改造版:在若依多租户管理后台之上,叠加了「多 Agent / 工具调用(MCP、Skill、内置工具)/ 知识库 RAG / 定时任务 / 计量统计」的企业级 AI 平台。一句话:**用户像配菜单一样配置智能体,后端把每次对话跑成可观测、可计量、可回放、可续跑的 Run**。

**改代码前必读**:`docs/` 目录是本项目的权威架构文档(全部中文),含横向总览、阅读地图、会话身份、14 篇模块文档、6 篇模块 API、1 篇表结构,且随代码持续校对同步。请先读 `docs/整体架构总览.md`,再按需读对应 `xxx模块.md` 或 `xxxAPI文档.md`。本文档只做索引与速查,不重复细节。

## 技术栈与数据落盘

- 后端:Spring Boot 3.5.14 / Java 17 / Maven 多模块;MyBatis + Druid + PageHelper
- AI 框架:Spring AI 1.1.5(BOM 导入)**但不用任何 `spring.ai.*` 自动配置**——模型由工厂按 DB 渠道在运行时动态构造
- 前端:Vue 3 + Element Plus + Vite(`ruoyi-ui/`)
- 浏览器插件:`extension/`(Chrome MV3 侧边栏「AgentHub」,渠道工具宿主,`@crxjs` + Vue 3,产物 `extension/dist`);桌面端:`desktop/`(Vue 3)

- **三端前端已收敛为「薄壳 + 两个私有包」**:聊天协议层 `@agenthub-cloud/chat`(WS JSON-RPC 传输/Run 状态机/渠道工具协议/chat REST)、聊天 UI 原子层 `@agenthub-cloud/ui`(聊天表面/会话/工作区组件/设计令牌),均为 GitHub Packages 私有包(装配读用户级 ~/.npmrc 的 read:packages token,CI 用 `PACKAGES_READ_TOKEN` secret)。三端只剩:页面壳 + `src/lib/{chatClient,uiKit}.js` 装配(桥注入)+ 端特有组件(desktop 的 SettingsModal/KbPanel/GraphViewer 等、ruoyi 的 WorkspacePanel/WorkspacePreviewDialog)。**协议/UI 变更改包发版,不要在端内重写**;包源码仓 `agenthub-chat-sdk`/`agenthub-ui`(同组织),UI 差异取舍记录在 agenthub-ui `docs/divergence-log.md`;宿主令牌副本(desktop/extension/ruoyi 各自的 ai-tokens.scss)以库内 tokens 为权威源。
- 官网落地页:`website/`(React 19 + Vite 8 + TypeScript,Framer Motion / Lucide / Three.js,独立于 Maven 与主前端)
- 主库 MySQL 8(`ai_*` + `sys_*`);知识库 PostgreSQL 14+ + pgvector(`kb_*` + 长期记忆 `mem_vector_*`);Redis(Run 事件总线 / 缓存);文件系统(`./agent-java/ai/` 工作区与上下文);S3 兼容对象存储(个人文件 `ai_user_file`,可选,默认关闭)
- 数据库双源见 `ruoyi/ruoyi-admin/src/main/resources/application-druid.yml`;AI 配置集中在 `application-ai.yml`(由 `application.yml` 经 `spring.config.import` 无条件引入)

## 常用命令

```bash
# 后端打包(根目录,产物 ruoyi-admin.jar)
mvn clean package -DskipTests

# 后端本地开发:IDE 运行 com.ruoyi.RuoYiApplication(ruoyi-admin 模块),端口 8080
# 前置:MySQL + PostgreSQL(pgvector) + Redis 已就绪

# 测试(AI 相关单测都在 ruoyi-system)
# -am 必须带:测试代码引用了 ruoyi/ruoyi-common/ruoyi-framework 的类(EncryptUtils、
# DataSourceScope、DynamicDataSourceContextHolder),不带则用本地仓库里的旧 jar,
# 测试编译期报「找不到符号」
mvn test -pl ruoyi/ruoyi-system -am
# 单个测试类 / 单个方法
# -am 会一并带上兄弟模块,它们没有匹配的测试,须关掉「没匹配就失败」
# (注意是 -Dsurefire.failIfNoSpecifiedTests,不是 -DfailIfNoSpecifiedTests)
mvn test -pl ruoyi/ruoyi-system -am -Dtest=ToolBudgetTest -Dsurefire.failIfNoSpecifiedTests=false
mvn test -pl ruoyi/ruoyi-system -am -Dtest=ContextCompactorTest#compactIfNeededInLoop_overThreshold_compacts -Dsurefire.failIfNoSpecifiedTests=false

# 前端
cd ruoyi-ui && npm install && npm run dev   # 开发
npm run build:prod                          # 构建

# 官网落地页(website/,独立于主前端)
cd website && npm install && npm run dev   # 开发,默认 :5173
npm run lint                               # oxlint
npm run build && npm run preview           # 构建 + 预览(产物 dist/)

# 浏览器插件(extension/,Chrome MV3 侧边栏)
cd extension && npm install && npm run dev   # 开发,crxjs HMR
npm run build                                # 构建,Chrome「加载已解压的扩展程序」选 extension/dist

# 部署:jar 方式启停
./ry.sh start|stop|restart|status
# 生产 CI 走 Jenkinsfile(Docker 构建 + docker compose 部署)

# 全新环境建库:按 sql/init/README.md 的顺序执行(MySQL 8 步 + PG 1 步)
# 注意:历史增量脚本已归档到 sql/patches/(分组清单见 sql/patches/README.md),建新库请用 sql/init/
```

接口文档:Springdoc,`/swagger-ui.html`。前端 `ruoyi-ui/src/api/` 与 `ruoyi-ui/src/views/ai/` 按模块一一对应(agent/channel/chat/job/kb/mcpServer/model/skill/tool)。

## 代码架构(需读多文件才能看懂的"大图")

Maven 多模块(模块分置 `ai/` 与 `ruoyi/` 两组目录),分层:

- **ruoyi-admin**:接入层。`web/controller/ai/*`(REST,含 AiChatRunController 等)、`web/websocket/chat/*`(JSON-RPC WebSocket `/ws/ai/chat`)、`web/core/config/SwaggerConfig` 等。
- **ruoyi-system**:AI 域核心,**绝大部分 AI 逻辑在这里**,三个包:
  - `com.ruoyi.system.ai`(agent 装配 / context 上下文 / memory 记忆(会话内 + longterm 跨会话长期记忆)/ metering 计量 / run 执行引擎 / session 访问控制 / trace 链路追踪 / tool)
  - `com.ruoyi.system.kb`(知识库:ingest/parser/chunker/vector/search/graph/policy 子包)
  - `com.ruoyi.system.tool`(工具生态:BuiltinTools/FileTools/ShellTool/DynamicMcpService/RecordingToolCallback/WorkspaceSandbox/channel 渠道工具 等)
- **ai-contract**:纯契约模块,只依赖 Jackson,不碰 Spring / 数据库 / RuoYi 实体。`com.ruoyi.ai.contract` 下按域分包(core / kb / workspace / model / job / artifact / event / tool / storage),跨层接口如 `WorkspaceStorage`、`ObjectStorage`、`ModelProvider`、`KnowledgeSearchPort`、`JobSchedulerPort` 都在这。**单独一层是为了让接口不被实现细节污染**——上层只认契约,换实现不动调用方。
- **ai-runtime**:`com.ruoyi.ai.runtime.event`,把现有 ChatEventJson 转成 v1 标准事件信封;迁移期 legacy 与 v1 双投递,业务生产者不必一次性改写。
- **ai-kb**:`com.ruoyi.ai.kb`,固定检索结果的模型文本与 UI 引用载荷格式。不依赖数据库与 RuoYi 实体,才能被核心与适配层共用。
- **ai-tool**:`com.ruoyi.ai.tool.spring`,Spring AI `ToolCallback` 与契约 `ToolExecutor` 的双向边界适配。唯一允许引 spring-ai 的 ai-* 模块,把框架类型挡在契约之外。
- **ruoyi-adapter**:适配层,`com.ruoyi.adapter` 下 kb / workspace / ai(model / job)/ tool / storage 把 ruoyi-system 的实现接到上述契约端口。**第三方 SDK(如 AWS SDK v2)只出现在这一层**,换厂商不扩散进核心。
- **ruoyi-framework / ruoyi-common**:若依原生框架与通用工具。
- **ruoyi-quartz**:调度。与 RuoYi `sys_job` 共享 Scheduler,**但 Job 实现层完全分叉**(AI 用 `AiJobDispatcher`/`AiJobReconciler`,不能混用 `AbstractQuartzJob` 与 `org.quartz.Job`)。
- **ruoyi-generator**:若依原生代码生成器。

**依赖方向**:`ai-contract` ← `ruoyi-system` ← `ruoyi-adapter` ← `ruoyi-admin`(右边依赖左边)。ai-runtime / ai-kb 由 ruoyi-system 直接依赖,ai-tool 只被 ruoyi-adapter 依赖。

**一次对话的主链路**(详见 `docs/聊天执行引擎.md`、`docs/智能体核心模块.md`):
`POST /ai/chat/run` → `ChatRunService.create`(落 `ai_chat_run`,CAS 抢 `uk_ai_chat_run_active` 唯一索引,并发返回 409)→ 立即返回 runId → `ChatRunExecutor` → `ChatTurnRunner` → `AgentContextFactory.buildForRun`(查 ai_agent + 关联工具/技能;知识库按**会话级多选**装配——存于 `ai_chat_session_kb`,非智能体固定绑定)→ `ChatModelFactory` 动态构造模型 → **`AgentToolLoop` 自建工具循环**(主/子共用,`internalToolExecutionEnabled=false`)→ `ChatRunEventBroker` 经 Redis 事件总线投递 → 各节点 WebSocket 推送 → 结尾 `LlmCallCollector` 差值记账 + 状态落 **SUCCEEDED**(不是 COMPLETED)。

## 关键设计决策(改代码时不要破坏)

1. **不依赖 Spring AI 自动配置**:`ChatModelFactory` / `EmbeddingModelFactory` / `ImageModelFactory` / `VideoModelFactory` / `TtsModelFactory` 全部手写,运行时从 `ai_channel` + `ai_model_channel` 权重表选渠道、解 key、构建模型,按 `channelId:modelName` 缓存;另有路由(modelId→供应)与渠道行两层 30s TTL 快照,命中路径零 SQL、apiKey 仅构造时解密一次。渠道变更发 `AiChannelChangedEvent`,工厂各自 `@EventListener` 按 `channelId:` 前缀精准清缓存(避免 Channel ↔ Factory 循环依赖);供应侧变更无事件,靠 TTL 兜底(≤30s)。
2. **ChatMemory 是追加语义**:`DbChatMemory` 直接实现 Spring AI `ChatMemory` 接口而非继承 `Repository`(绕开框架 `saveAll` 的覆盖语义,保住 `ai_chat_message` 审计流);工具往返以 `assistant(tool_calls)` + `tool` 真实消息跨轮保留(对标 OpenCode)。上下文控制**两层**(2026-10-18 从三层收敛,对标 pi):`ContextCompactor` 是唯一主力,**两处触发** —— 每轮开始前(`ChatTurnRunner`,装配之前)+ 工具循环内每批结果之后(`AgentToolLoop.applyContextCompact`,压缩成功即 `rebuildAfterCompact` 从 DB 重建消息列表,边界按 `ContextBudget.target` 收敛);`ContextOverflowGuard`(发送前按整轮丢弃)是压缩失败或仍超线时的兜底。**原轮内清理层 `ContextCleaner` 已删除**:它回写的 `pruned` 标记被 `DbChatMemory` 装配时消费,清一次就**永久**降级,而 6 万 token 的固定触发线让 200k 窗口只用到 31% 就开始毁上下文 —— 写代码的会话里工具结果就是工作材料,清掉只会让模型重读。详见 `docs/上下文与记忆模块.md §2.9`。**改造后新增一条调参链约束**(与决策 11 的四级超时同理):
   压缩线必须早于工具预算的两道闸,否则 run 会先被工具预算终止、压缩永远轮不到 ——
   ① `ai.chat.tool.max-total-chars`(字符,÷4 折成 token)> 压缩线对应的工具贡献;
   ② 压缩线 < `ai.chat.tool.soft-token-ratio × inputBudget`。
   **压缩走绝对预留式**(2026-10-18 改,对标 pi 的 `shouldCompact`):触发线
   `inputBudget − ai.chat.context.compact.reserve-tokens`(16384),目标线
   `keep-recent-tokens`(20000,绝对值不随窗口缩放,语义同 pi 的 `keepRecentTokens`)。
   比例制在超大窗口上会把触发线推到荒谬的绝对值(1M 窗口 ×60% = 52 万),而「留多少才够
   模型接着干活」与窗口多大无关。现值:deepseek 触发线 85.6 万(98.1%)、目标 2 万,
   ① 100 万字符≈25 万 token,② **0.99/0.995**。
   **触发线与压缩幅度是一对**:pi 敢在 ~98% 触发是因为压完只剩 2 万 token + 摘要,
   一次释放几乎整个窗口;比例制「60% 触发压到 40%」每次只腾 20%,压缩调用频繁得多。
   想减少压缩次数就调小 `keep-recent-tokens`,不是抬高触发线。
   代价要清楚:触发线贴预算上限意味着压缩介入前每轮 prompt 很大,且压缩失败时留给
   `ContextOverflowGuard` 的余地只有 reserve 这点 —— 这是用成本换上下文完整性。
   需要成本闸时开 `trigger-max-tokens`(默认 0 关闭,设 20 万可把 deepseek 的成本压到约 1/4)。
   `sys_config` 的 `ai.context.compactThreshold` / `compactTarget` 两个键**已废弃**(比例制遗留)。
   这条链原先由已删除的清理层隐式配平;清理层删掉后必须显式维持,
   `ContextBudgetTest#threshold_firesBeforeToolBudgetSoftCeiling` 钉住 ②。
   第一层(工具输出截断)**按方向裁**:`ToolResultText.keepFor(toolName)` 给 bash 保尾、read/grep/find/ls 保头、未知工具两端各半,且相反端恒留一小块 —— 两端分别装着 bash 的「全文路径」和 read 的「Continue with offset=N」,一刀切会把模型取回全文的唯一线索切掉;方向**三处同源**(本轮 / 跨轮重建 / tokens),漏传等于每轮改一遍消息前缀。bash 截断时全文落**会话工作区** `truncated/`、提示里给工作区相对路径(原先落系统临时目录,`ProjectPaths.resolve` 一律拒绝工作区外绝对路径,模型根本读不到)。
   压缩提要是**结构化**的(`SUMMARY_TEMPLATE`:目标 / 约束与偏好 / 进展 / 关键决策 / 下一步 / 关键上下文),第二次压缩走**增量更新**(`<previous-summary>` 带上一份正文 —— 新 SUMMARY 会顶掉旧的,不续写就把第一份里的目标与待办整段丢掉),附录(`<read-files>` / `<modified-files>` / 技能规则原文)由 `SummaryAppendix` 直接拼接并跨压缩累计,**喂模型前必须先摘掉**(否则模型抄一遍、代码再拼一遍)。
3. **Run 引擎与 WebSocket 解耦**:`ChatRunEventBroker` 三投递(Stream 实时回放 + Redis Pub/Sub 跨实例广播 + 进程内 ApplicationEvent),长对话可跨节点,任一节点完成一轮推理所有持同 runId 的连接都能收到。chunk 消费经 `AgentToolLoop` 的 `publishOn(boundedElastic)` 离开 WebClient 共享的 nio 事件循环;每事件 Redis 往返 6→2 次(INCR 先行,其余 5 步一次 pipeline);seq 单调性的最终保证是 broker 的 per-run `synchronized` 临界区,与线程归属无关。
4. **LLM 用量用「差值记账」**:`LlmCallCollector.flushPending` 以上一轮快照做差(Spring AI 工具循环里 token 是累计值,直接 sum 会指数级虚高)。
5. **工具预算 + 工具确认是全局拦截器**:`ToolBudgetRegistry`(轮次/字符/token 三层上限 + 会话级累计,配置在 `application-ai.yml` 的 `ai.chat.tool.*`;并行执行开关在 `ai.chat.run.*`,与预算分属两个节点)。**轮次那一层默认已关闭**(`max-rounds: 0` / `hard-max-rounds: 0`,`<=0` 即不限,对标 pi 的 agent loop —— 它没有任何迭代计数器):50 轮会在压缩线之前先把 run 掐掉,压缩就永远没机会介入。关掉后按次数拦截的只剩 `ai.chat.run.max-tool-loop-iterations`(默认 1000,防模型与工具形成稳定环),其余收敛都按体积或时间算(字符上限 / prompt 比例 / 压缩 / `max-duration-seconds`)、`ToolConfirmBroker`(危险工具人工确认)、`RecordingToolCallback` 包裹所有工具调用自动获得记账/事件/沙箱绑定。
6. **知识库分维度物理分表**:`kb_vector_{768,1024,1536,3072}` 绕开 pgvector HNSW 2000 维索引上限;3072 维只能全表扫但带 `kb_id` 过滤可控。索引策略走 `kb_index_policy_version` 的 active/previous/desired 三指针。
7. **systemPrompt 静态、消息前缀稳定**:消息顺序固定为 `[system] + [记忆历史] + [本轮 user]`,历史只追加,保住上游 KV-cache 前缀命中率。工具往返作为真实消息躺在历史里,不再额外注入工具摘要。
8. **工作空间物理隔离**:`workspace-root` 显式独立目录(配置值 `./agent-java/ai/workspace`,绑 `ruoyi.ai.tool.workspace-root`),按 sessionId 隔离,与 RuoYi `/profile/**`(GET 免鉴权)解耦,避免 AI 产出文件匿名可下载。注意它必须在 yml 里显式配:留空会回退到代码默认 `{ruoyi.profile}/ai-workspace`,而那恰是被 `/profile/**` 匿名暴露的目录。会话访问统一走 `SessionAccessGuard`。
9. **会话身份与访问控制**:AI 会话鉴权集中在 `com.ruoyi.system.ai.session`,多端/订阅统一走 `ChatWebSocketTicketService`;改动前读 `docs/会话身份与访问控制.md`。
10. **上游模型清单落库**:`ai_upstream_model` 按渠道存可用模型,导入与供应候选都查它而非实时打上游。非自定义渠道由“同步”全量覆盖(先拉取成功再删旧数据,空列表拒绝覆盖);自定义渠道手动维护。同步只动清单表,不碰 `ai_model` / `ai_model_channel`,失配的供应打“上游已下架”角标由人决定去留。
11. **Run 链路四级超时收敛**:①主 LLM 流分段空闲超时(`ai.chat.run.llm-idle-timeout-seconds`)、②串行工具批次超时(`tool-batch-timeout-seconds`)、③压缩调用超时(`ai.chat.context.compact.timeout-seconds`)、④Run 无活动兜底(`max-duration-seconds`,`ChatRunExecutor` 按事件总线最后活动时间判定;连续无事件才结束,长任务只要有 token/工具事件就不会被总时长掐断)。心跳/stale 只覆盖进程死亡,这四层才覆盖「线程活着但永久阻塞」的永久 RUNNING。调参保持约束链:②>子 agent 合法总时长>①>串行工具静默期、④>①②③典型组合。**四层都罩不到 `ChatTurnRunner.run()` 的同步前奏**(装配 → 压缩 → `buildInitialMessagesForRun` 里的记忆检索),那段在 `awaitTerminal` 之前跑,取消时 `disposable` 还是 null:靠 `ai.embedding.*` 的有界超时(新建模型客户端一律显式设超时,别用框架默认重试)+ `ai.memory.retrieve.timeout-seconds` 硬截止 + `ActiveRun#wakeBlockedWorker` 的中断唤醒三者兜。详见 `docs/聊天执行引擎.md` §3.3。
12. **装配行走 AgentAssemblyCache**:`com.ruoyi.system.ai.agent.AgentAssemblyCache` 提供 agent/tool/skill/model 四类 DB 行的 30s TTL 快照;经 Service 的增删改发 `AiConfigChangedEvent` 即时失效(事件式避免 Service↔Cache 循环依赖),直改库 ≤30s。稳态每轮装配 SQL 从 11+2N+2S+k+5 降到 1(仅会话 KB 实查)。**必须实时**的 ToolCallbackRegistry(MCP 掉线)与 `require_confirm`(ToolPolicyService 独立快照)不经过它;缓存返回共享实例,消费方只读。
13. **跨会话长期记忆:全自动、零工具、两层隔离**:`com.ruoyi.system.ai.memory.longterm` 包实现。写侧 `ContextCompactor` 压缩搭车(经 `MemoryExtractor.persistFacts` 统一去重/supersede/补向量)+ `IdleSessionExtractScheduler` 空闲兜底提炼(带失败退避),落 `ai_memory` 台账 + PG `mem_vector_*`;读侧 `MemoryRetriever` 每轮向量检索注入**发送版** user 消息前(落库存原话,不污染 `ai_chat_message` 审计流)。`userId` 永远强制,`agent_id=0` 用户层 / `>0` agent 层,`MemoryTenant` 构造即校验。向量模型默认跟随 `sys_config` 的 `kb.default.embeddingModel`(`ai.memory.embedding-model-code` 可覆盖),30s TTL。**坑**:搭车层级一律 agent 层(不做「升用户层」判定);`max-per-*-scope` 已配置但无消费方(条数上限未落地);`embedding_dim`/`embedding_model` 是死列(写侧 embedding 失败无补偿)。详见 `docs/上下文与记忆模块.md §7`。
14. **个人文件与会话工作区是两套存储,不能合并**:desktop「文件」菜单走 `ai_user_file` + S3 兼容对象存储(`com.ruoyi.system.ai.userfile` 包,契约 `ObjectStorage` 在 ai-contract、实现 `S3ObjectStorageAdapter` 在 ruoyi-adapter,AWS SDK 只出现在适配层)。**不要把会话工作区也搬到对象存储**:`ShellTool` 用 `ProcessBuilder` 跑真实 `bash`、`FileTools` 有 26 处 `java.nio.Files.*`,对象存储没有 POSIX 语义,搬过去等于放弃 shell 与文件工具能力。两者之间只能**拷贝**:`/ai/files/save-from-workspace` 把工作区产出收进个人空间(前端入口在工作区抽屉每行),`/ai/files/{id}/attach` 反向把对象拷进会话 `uploads/`(接口保留,前端暂未暴露);两个方向共用 `persist`,配额与秒传一视同仁。同理 `ObjectStorage`(扁平 key + 预签名)与既有的 `WorkspaceStorage`(相对路径 + 目录树 + etag CAS)刻意不合并。配置分两段:`ruoyi.ai.storage.*` 管连接、`ruoyi.ai.user-file.*` 管配额,换厂商不该顺带改配额。**C 端与管理端是两套**:`/ai/files`(desktop,无权限点、归属焊在 SQL 的 where 里)与 `/ai/userfile`(ruoyi-ui,`ai:userfile:*` 权限点、跨用户),Mapper 里管理端方法一律 `admin` 前缀,让「能看到别人数据」在调用点可见。详见 `docs/个人文件模块.md`。
15. **渠道工具:执行体在客户端、进程内挂起、同 callId 补发**:浏览器插件把工具定义声明到 `ai_chat_session.client_tools`(新会话首轮捎在 run.create 上——REST 与 WS 两条路都要,`capabilitiesVersion` 幂等),装配期**仅顶层 agent** 在 tools 末尾追加 `ChannelToolCallback`(照常包 RecordingToolCallback,`toolSource="channel"`;子 agent 跑在后台够不到客户端,不装配)。调用时 `ChannelToolBroker`(照抄 ToolConfirmBroker 的进程内挂起)经事件总线发 `tool_call_request`(**不落投影 step**)并挂起等回传,WS `chat.tool.result` / REST `/ai/chat/run/{runId}/tool-result` 唤醒;客户端断线超 `ai.chat.tool.channel.disconnect-grace-seconds` 快速失败,重连订阅在 replay 之后**同 callId 补发**、插件按 callId 幂等不重跑(写操作不可重跑)。截图上传当前会话工作区的 `outputs/`，只回传 `workspacePath`，服务端从本地或 MCP 远端工作区取回并送进下一轮视觉上下文(`PromptMediaBuffer`);`mediaFileId` 仅保留旧客户端兼容。客户端已声明 `screenshotTab` 时不装配服务端 `captureScreenshot`(`CLIENT_SUPERSEDES`)。**服务端 require_confirm 对渠道工具不生效**(不在 ai_tool 表,恒 false),确认在客户端 confirmPolicy 两档做。详见 `docs/渠道工具与浏览器插件.md`。

16. **应用发布 = 一次配网关 + 每次只传文件**:发布把 `app/dist` **整目录替换**到 `{ruoyi.ai.app.publish.root}/{域名}/`,由网关域名(`{前缀}.{domain-suffix}`)反代回本服务 `/ai/app/site/**`(匿名,按请求 **Host** 反查 `ai_app_publish`,未命中/已下线 404;无扩展名的深链回落 `index.html`,带扩展名的缺失资源 404)。网关侧只**一次性**配泛域名站点 + 泛域名证书,发布本身不动 nginx、不签证书(所以 nginxWebUI 必须支持 DNS 验证或手动上传证书,现网那版不支持 HTTP 文件验证)。域名只填前缀,禁中文/保留字/超配额在 `AppPublishDomains` 拦;撤销发布是**物理删行 + 删目录** —— `uk_ai_app_publish_domain` 是唯一键,软删会继续占住域名。发布后可选从网关探一次 HTTPS(SNI + 证书域名校验),结论落 `verify_status/message`。**发布页是纯静态站点,没有宿主 postMessage 注入,拿不到应用令牌** —— 所以公网页的数据走**服务端代理**,而不是把令牌注进页面(令牌一旦下发,换权限、改作用域都要等页面重新构建)。网关把发布域名的**所有**路径都转给平台,于是页面请求同源的 `/app-data/**` 也落在 `site()` 上:`AiAppController.site` 先认数据请求交给 `AppPublicDataProxy`(写方法由 `siteData` 单独映射,因为 `site()` 只接 GET),由它按 **Host** 反查 appId、现签一枚 120s 的令牌(`app_{id}_public`)代打 PostgREST 再透传(`Prefer` / `Content-Range` / `Location` 都要带,少一个 insert 就拿不回新行)。于是 PostgREST 不必公网暴露、不用配 CORS、页面手里那枚 appToken 是占位串、应用代码一行不改(**存量应用不用重新构建**)。另需 `AppPageBridge` 给公网页注入一份上下文 —— `data.ts` 在发第一个请求**之前**就要它,光有服务端代理救不了。**读写都放行,这一层不做人的鉴权**:公网请求没有平台身份,拿到链接的任何人都能改数据;限制谁能动由**应用自己**做(自建用户表与登录,同 Supabase anon key)。焊死的只是**作用域**,与「谁能访问」无关:schema 按 Host 设定、路径只允许单段表名(`rpc/` 拒,函数可能以定义者权限运行)、角色无 DDL 与 truncate。不接受这个前提就关 `ruoyi.ai.app-data.public-access-enabled`(页面退回「没有拿到宿主上下文」),改用内部协作链接。角色在 `provision` 时建,存量应用每次 `publish` 由 `ensurePublicRole` 幂等补建(并顺手清掉同日短暂存在过的只读 `_reader`)。应用名不再默认取会话标题:模型开工前用 `appCreate` 定名(`resolveForSession` 的 6 参重载)。详见 `docs/应用模块.md` §6。

## 已知约束(踩坑清单)

- `agent-java/`、`uploadPath/`、`sql/backup/` 均已 gitignore,是运行时数据/本地产物,不要提交。
- 生产多实例必须把 `workspace-root` / `context-path` 指向共享持久卷(NFS/OSS/S3),否则 AI 写出的文件与上下文跨节点不共享。
- MCP 保活 `ruoyi.ai.tool.mcp-keepalive-seconds: 30` 必须小于链路最短空闲超时(如 nginx 默认 60s),否则连接被悄悄掐掉。
- **不要往 `application-ai.yml` 添加 `spring.ai.*` 配置**;若未来引入 Spring AI starter,需做 FQCN 排除,避免与本系统自构造的模型 bean 冲突。
- 表名与脚本名不等价:`ai_agent_appearance.sql`、`ai_tool_policy.sql`、`ai_chat_attachment.sql`、`ai_llm_call_cache_tokens.sql` 等只是 ALTER 加列的增量脚本,不是新表。
- 长对话断线续跑:Run 持久化在 `ai_chat_run`,客户端按 `afterSeq` 从 Redis 订阅回放,DB 快照兜底;不要在 WebSocket handler 里直接驱动 LLM。
- 渠道工具的服务端确认是空转的:`ToolPolicyService.requireConfirm` 只读 `ai_tool` 表,渠道工具不在表里恒 false;危险操作确认在客户端 confirmPolicy(默认档全不弹)。`application-ai.yml` 的 `channel.enabled` 注释里的注入面前提(读网页 Agent 不挂 bash/文件写)是部署约束。
- **装前端依赖必须显式指定公共源**:`npm i <pkg> --registry=https://registry.npmmirror.com`。本机 npm 的 registry 配的是私有代理(`npm.cnb.cool/...`),直接 `npm i` 会把 `package-lock.json` 里这个包的 `resolved` 写成该代理地址;而前端镜像构建(`Dockerfile.front` 的 `npm ci`)只挂载 GitHub Packages 令牌、拿不到那个源,`npm ci` 严格按 lock 的 URL 拉包,于是**整个前端构建失败**。lock 里其余 170 个包都走 `registry.npmmirror.com`,所以平时察觉不到。判断方法:`grep -oE '"resolved": "https://[^/]+' desktop/package-lock.json | sort | uniq -c`,出现 npmmirror / npm.pkg.github.com 之外的源就是踩了这个坑。
- `extension/README.md` 的浏览器工具清单仍是 24 工具时代旧文案,以 `extension/src/tools/browserTools.js` 实际注册的 15 个为准;**三端聊天协议层已收敛到 `@agenthub-cloud/chat` 私有包**(GitHub Packages,装配单例在 `desktop|extension/src/lib/chatClient.js`,旧协议副本已删除),协议变更改 SDK 发版,不再有两侧同步问题;协议语义规格见 `docs/superpowers/specs/2026-09-05-chat-sdk-design.md`。
