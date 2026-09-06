# 协议接入实施计划(阶段 1:desktop + extension 换用 @agenthub-cloud/chat)

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** desktop 与 extension 两个孪生前端接入已发布的 `@agenthub-cloud/chat@^0.1.0`（GitHub Packages 私有包），删除各自的 5+2 个协议副本文件；三端协议漂移 bug（重连死锁/TDZ/首轮捎带）随 SDK 自动修复。UI 组件不动（那是阶段 2-5）。

**Architecture:** 每端新建一个装配模块（`src/lib/chatClient.js`，createChatClient 单例）+ 把旧 `useChatRun` 重写为 ~40 行**形状适配器**（SDK `useChatRun` 的返回用 writable computed 映射回旧形状 `{turns, status, activeRun, connectionState, ...方法}`，调用点零改动）；`api/chat.js` 改为 `client.rest` 的转发 shim；extension 的 `chat/clientTools.js` 重写为 SDK registry 的装配+转发（`browserTools.js` import 路径不变）。规格见 `docs/superpowers/specs/2026-09-06-ui-kit-design.md` §7 第 1 步与 `2026-09-05-chat-sdk-design.md`。

**Tech Stack:** 前端不动栈（Vue 3 + Vite + Pinia）；新增依赖 `@agenthub-cloud/chat@^0.1.0`。

**仓库与分支:** 主仓 `/Users/zhanglinlin/IdeaProjects/agent`，沿仓库惯例直接在 main 提交（用户全程授权提交推送）。desktop/extension 是主仓内独立 npm 项目，各自 `npm install`。

**前置（已完成）:** 本机 `~/.npmrc` 已配 `@agenthub-cloud` scope + token（已实测可安装）；SDK 仓 `CONSUMERS.md` 为配置依据。

**移植纪律（沿用 chat-sdk 计划的约定）:** 本计划是「换实现不改行为」——除下列三类外，任何行为变化都是迁移 bug：①SDK 修复的三个已知 bug（重连死锁/TDZ/首轮捎带，属预期行为改进，回归清单单独列出）；②适配器必须补齐的形状差异（writable computed）；③confirm 拒绝语义统一为「false/reject 都回传 false」（ruoyi-ui 版语义，SDK 已统一）。

---

## File Structure（每端改动清单）

```
desktop/                                   extension/
├─ .npmrc                                  ├─ .npmrc                      # 新增(scope 两行,无 token)
├─ package.json                            ├─ package.json                # +@agenthub-cloud/chat
├─ src/
│  ├─ lib/chatClient.js                    ├─ lib/chatClient.js           # 新增:装配单例
│  ├─ api/chat.js                          ├─ api/chat.js                 # 改写:client.rest 转发 shim
│  ├─ composables/useChatRun.js            ├─ composables/useChatRun.js   # 重写:~40 行形状适配器
│  ├─ chat/clientTools.js                  ├─ chat/clientTools.js         # 重写:registry 装配+转发
│  └─ (以下删除)                           └─ (以下删除)
│     api/chatRpc.js                          api/chatRpc.js
│     chat/types.js                           chat/types.js
│     chat/kbHits.js                          chat/kbHits.js
│     composables/useTurnBuilder.js           composables/useTurnBuilder.js
│     chat-ui/composables/workspaceChanges.js chat-ui/composables/workspaceChanges.js
```

消费点切换（机械改 import）：`views/ChatView.vue`（两端）、`chat-ui/components/{ChatMessage,ProcessNode,CitationsView,steps/AgentStep}.vue`（两端）、`chat-ui/components/MessageInput.vue`（仅 extension）、`tools/browserTools.js`（仅 extension，import 路径不变）。

---

### Task 1: desktop 装配层

**Files:** Create: `desktop/.npmrc` `desktop/src/lib/chatClient.js`；Rewrite: `desktop/src/api/chat.js` `desktop/src/composables/useChatRun.js`

- [ ] **Step 1: 写 `desktop/.npmrc`**（提交进仓库，**无 token**——token 只在用户级 `~/.npmrc`）

```ini
@agenthub-cloud:registry=https://npm.pkg.github.com
always-auth=true
```

- [ ] **Step 2: 安装依赖**：`cd desktop && npm install @agenthub-cloud/chat@^0.1.0`。验证 `npm ls @agenthub-cloud/chat` 出现 0.1.x。若 401：检查 `~/.npmrc` 的 token 行。

- [ ] **Step 3: 写 `desktop/src/lib/chatClient.js`**（新代码，全量）

```js
/** 协议装配单例:环境耦合(http/token/baseUrl)的唯一收口,全 app 共享一个 client。 */
import { createChatClient } from '@agenthub-cloud/chat'
import request from '../api/request'
import { getToken } from '../utils/auth'

export const client = createChatClient({
  http: request,
  tokenProvider: () => getToken(),
  baseUrl: import.meta.env.VITE_APP_BASE_API || '/dev-api'
})
```

（以 `desktop/src/utils/auth.js` 实际导出核对 `getToken` 函数名；`request` 为 desktop 现有 axios 封装 `api/request.js` 默认导出。）

- [ ] **Step 4: 改写 `desktop/src/api/chat.js` 为转发 shim**（原 68 行实现删除；消费方 ChatView 的 `import { getContextUsage, rollbackLastTurn } from '../api/chat'` 不动）

```js
/** chat 域 REST 转发层:实现已收敛到 @agenthub-cloud/chat 的 client.rest。 */
import { client } from '../lib/chatClient'

export const createChatRun = client.rest.createChatRun
export const getChatRun = client.rest.getChatRun
export const getChatRunState = client.rest.getChatRunState
export const getActiveChatRun = client.rest.getActiveChatRun
export const getLatestChatRun = client.rest.getLatestChatRun
export const cancelChatRun = client.rest.cancelChatRun
export const confirmChatTool = client.rest.confirmChatTool
export const createChatWebSocketTicket = client.rest.createChatWebSocketTicket
export const getContextUsage = client.rest.getContextUsage
export const rollbackLastTurn = client.rest.rollbackLastTurn
```

- [ ] **Step 5: 重写 `desktop/src/composables/useChatRun.js` 为形状适配器**（旧 1050 行实现删除）

```js
/**
 * useChatRun:协议层已收敛到 @agenthub-cloud/chat,本文件只是旧返回形状的适配器。
 * 旧形状 {turns,status,activeRun,connectionState,...方法}(独立 refs)→ SDK {state,...方法}。
 * turns 是可写 computed:ChatView 存在 run.turns.value = [...] 直接赋值,set 转发 engine.setTurns。
 */
import { computed } from 'vue'
import { useChatRun as useSdkChatRun } from '@agenthub-cloud/chat/vue'
import { client } from '../lib/chatClient'
import { clientTools } from '../chat/clientTools'
import { confirmDanger } from '../utils/confirm'
import { toast } from '../utils/confirm'

export function useChatRun(options = {}) {
  const run = useSdkChatRun(client, {
    onToolConfirm: info => confirmDanger(
      `智能体请求执行危险操作「${info.name}」。\n\n${info.argsPreview || '(无入参预览)'}\n\n是否允许执行？`
    ),
    onNotice: (message, type) => toast(message),
    clientTools,
    ...options
  })
  const state = computed(() => run.state.value)
  const turns = computed({
    get: () => run.state.value.turns,
    set: value => run.setTurns(value)
  })
  return {
    turns,
    status: computed({ get: () => run.state.value.status, set: v => { run.state.value.status = v } }),
    activeRun: computed(() => run.state.value.activeRun),
    connectionState: computed(() => run.state.value.connectionState),
    send: run.send,
    resume: run.resume,
    recoverSession: run.recoverSession,
    watchSession: run.watchSession,
    reconcileRun: run.reconcileRun,
    setTurns: run.setTurns,
    detach: run.detach,
    abort: run.abort
  }
}
```

（执行核对：①`utils/confirm` 的 `confirmDanger(message)` 与 `toast(message)` 实际签名以源文件为准调整；②SDK `UseChatRunReturn` 暴露的方法名以 `node_modules/@agenthub-cloud/chat/dist/index.d.ts` 为准——上列九个方法若与 dist 有出入，以 dist 补齐/删减，并在报告说明；③`status` setter 仅防写，旧代码若从不写 status 可去掉 setter——先 grep 确认。）

- [ ] **Step 6: 暂不删副本**（Task 2 消费点切完再删）。`npm run build` 必须绿（此时新旧并存但 adapter 已生效）→ 提交：

```bash
git add desktop && git commit -m "feat(desktop): 接入 @agenthub-cloud/chat——装配层与 useChatRun 形状适配器"
```

---

### Task 2: desktop 消费点切换与副本删除

**Files:** Modify: `desktop/src/views/ChatView.vue`、`desktop/src/chat-ui/components/{ChatMessage,ProcessNode,CitationsView,steps/AgentStep}.vue`；Delete: `desktop/src/api/chatRpc.js`、`desktop/src/chat/types.js`、`desktop/src/chat/kbHits.js`、`desktop/src/chat/clientTools.js`、`desktop/src/composables/useTurnBuilder.js`、`desktop/src/chat-ui/composables/workspaceChanges.js`

- [ ] **Step 1: 切 ChatView**：`import { chatRpc } from '../api/chatRpc'` → `import { client } from '../lib/chatClient'`，文件内 `chatRpc.` → `client.rpc.`；`import { buildTurns, applyRunStates, ... } from '../composables/useTurnBuilder'` → `from '@agenthub-cloud/chat'`（按 ChatView 实际 import 的符号清单核对——SDK 导出 buildTurns/applyRunStates；`isTerminalRunStatus/terminalRunLabel` 若被引用同样从 SDK 拿）。先 `grep -n "chatRpc\|useTurnBuilder" desktop/src/views/ChatView.vue` 列全再改。

- [ ] **Step 2: 切 4 个 chat-ui 组件**：`from '../../chat/types'` → `from '@agenthub-cloud/chat'`（EVENT_TYPES/STEP_TYPES/UI_ARTIFACT_NAMES/isSupportedUiArtifact/isTerminalRunStatus 等，逐文件按实际 import 的符号改）。

- [ ] **Step 3: 删 6 个副本文件**（上文 File Structure 清单）。

- [ ] **Step 4: 悬空引用门禁**（必须零输出才算过）：

```bash
cd desktop && grep -rn "api/chatRpc\|chat/types\|chat/kbHits\|useTurnBuilder\|chat/clientTools\|chat-ui/composables/workspaceChanges" src --include="*.vue" --include="*.js"
```

- [ ] **Step 5: `npm run build` 绿 → 提交**：

```bash
git add -A desktop && git commit -m "refactor(desktop): 删除协议副本,消费点切换到 @agenthub-cloud/chat"
```

---

### Task 3: desktop 回归验收

- [ ] **Step 1: dev 启动**：`cd desktop && npm run dev`，应用能起、登录页正常。
- [ ] **Step 2: 手工回归清单**（用户配合或按可用环境执行）：登录→建会话→发消息（流式/思考条/工具卡片）→危险工具确认弹窗→工作区抽屉→会话侧栏增删→断网重连续传→暗色主题切换→**新增行为**：发起会话后 SDK 空工具清单不声明（后端 `ai_chat_session.client_tools` 不被洗掉）。
- [ ] **Step 3: 提交任何修补**，汇报回归结果（哪些过了、哪些环境没法验）。

---

### Task 4: extension 装配层

**Files:** Create: `extension/.npmrc` `extension/src/lib/chatClient.js`；Rewrite: `extension/src/api/chat.js` `extension/src/composables/useChatRun.js` `extension/src/chat/clientTools.js`

- [ ] **Step 1: `.npmrc` 同 Task 1 Step 1；`npm install @agenthub-cloud/chat@^0.1.0`。**
- [ ] **Step 2: `extension/src/lib/chatClient.js`**——同 Task 1 Step 3（以 `extension/src/api/request.js`、`extension/src/utils/auth.js` 实际导出核对）。
- [ ] **Step 3: `extension/src/api/chat.js` 改 shim**——同 Task 1 Step 4。
- [ ] **Step 4: 重写 `extension/src/chat/clientTools.js`**（旧 157 行旧版实现删除——注意 extension 现文件已是新版语义，但 SDK 版更完整，以 SDK 为准）

```js
/**
 * 渠道工具装配:registry 收敛到 @agenthub-cloud/chat,本文件只做端侧装配与转发。
 * browserTools.js 的 import 路径保持不变。
 */
/* global __CLIENT_TOOLS_VERSION__ */
import { createClientToolRegistry } from '@agenthub-cloud/chat'
import { client } from '../lib/chatClient'
import { toast } from '../utils/confirm'

export const clientTools = createClientToolRegistry({
  rpc: client.rpc,
  version: typeof __CLIENT_TOOLS_VERSION__ !== 'undefined' ? __CLIENT_TOOLS_VERSION__ : '0',
  clientType: 'browser_ext',
  onNotice: message => toast(message)
})

export const defineClientTool = clientTools.defineClientTool
export const snapshot = clientTools.snapshot
export const declarePayloadFor = clientTools.declarePayloadFor
export const markDeclared = clientTools.markDeclared
export const declare = clientTools.declare
export const handleToolCallRequest = clientTools.handleToolCallRequest
export const resetForTest = clientTools.resetForTest
```

（`window.defineClientTool` 挂载若 extension 的 MV3 环境依赖它（console 调试），在新文件尾补回同款挂载。）

- [ ] **Step 5: 重写 `extension/src/composables/useChatRun.js` 为形状适配器**——同 Task 1 Step 5，差异：extension 的 `confirmDanger/toast` 来自 `../utils/confirm`（以实际导出核对）。
- [ ] **Step 6: `npm run build` 绿 → 提交** `feat(extension): 接入 @agenthub-cloud/chat——装配层/clientTools 装配/useChatRun 适配器`。

---

### Task 5: extension 消费点切换与副本删除

**Files:** Modify: `extension/src/views/ChatView.vue`、`extension/src/chat-ui/components/{ChatMessage,ProcessNode,CitationsView,steps/AgentStep,MessageInput}.vue`、`extension/src/tools/browserTools.js`（import 路径不变，仅核对）；Delete: 同 desktop 的 6 个副本。

- [ ] **Step 1-4: 同 Task 2**（extension 的 ChatView 还要核对 `run.turns.value = [...]` 写入用法在适配器下行为不变——可写 computed 已覆盖）。
- [ ] **Step 5: 悬空引用门禁（零输出）+ `npm run build` 绿 → 提交** `refactor(extension): 删除协议副本,消费点切换到 @agenthub-cloud/chat`。

---

### Task 6: extension 回归验收

- [ ] **Step 1: `npm run dev` → Chrome「加载已解压的扩展程序」选 `extension/dist`（`npm run build` 产物）→ 侧边栏登录。**
- [ ] **Step 2: 手工回归清单**：共通清单同 Task 3，**外加**：①浏览器工具全链路（让 agent 截图/读页面，`chat.tool.result` 回传正常）；②**补发幂等**（侧边栏关闭再打开回连，未回传调用按 callId 补发、不重跑）；③首轮声明捎带（新会话首轮后后端 `ai_chat_session.client_tools` 有 15 个浏览器工具、`capabilitiesVersion` 非空）。
- [ ] **Step 3: 提交修补，汇报回归结果。**

---

### Task 7: 主仓文档同步

- [ ] **Step 1: CLAUDE.md**——第 16 行附近「与插件共享 clientTools 协议副本」「`extension/src/chat/clientTools.js` 与 `desktop/src/chat/clientTools.js` 是同一协议的两份副本,改协议两侧同步」等表述改为「协议层已收敛到 `@agenthub-cloud/chat`（私有 npm 包），三端不再持有副本；chat SDK 语义见 `docs/superpowers/specs/2026-09-05-chat-sdk-design.md` 与 SDK 仓 README」。第 90-91 行附近涉及 `AgentToolLoop`/broker 的描述核对不受影响（后端未动）。
- [ ] **Step 2: `docs/渠道工具与浏览器插件.md` 与 `docs/聊天对话模块.md`** 中「协议层副本：desktop/... 两边一起改」的表述同样改为指向 SDK。
- [ ] **Step 3: 提交** `docs: 协议层收敛说明——三端副本已删除,指向 @agenthub-cloud/chat` → push。

---

## Self-Review 记录

1. **规格覆盖**：chat-sdk 规格 §6 阶段 1 的验收（对话/工具确认/断线重连/补发幂等/发 0.1.x 依赖）→ Task 3/6；UI-kit 规格 §7 第 1 步 → 本计划整体；CONSUMERS.md 的项目级 .npmrc → Task 1/4 Step 1。
2. **占位符**：新代码（chatClient/adapter/shims/clientTools 装配）全量给出；消费点切换为「先 grep 列全再机械替换」+ 符号核对指令，无 TBD。
3. **类型/形状一致性**：旧 useChatRun 返回形状（:746 实测 `{turns,status,activeRun,connectionState,send,resume,recoverSession,watchSession,reconcileRun,setTurns,detach,abort}`）↔ 适配器逐一映射；`run.turns.value = [...]` 写入 → writable computed；SDK 方法名以 dist d.ts 为核对基准（Step 内注明）。
4. **已知行为变化（预期，非 bug）**：重连死锁修复；desktop 空清单不声明（旧行为是会洗清单？否——desktop 旧版 declarePayloadFor 是旧实现（无空清单保护），接入 SDK 后获得保护，回归清单已列）；confirm 拒绝/close 也回传 false（desktop 旧行为是静默，现统一回传，防工具线程挂起）。
