# 浏览器插件工具层对齐业界成熟实现 — 设计

日期:2026-09-19
状态:已确认(用户拍板"对齐成熟插件工具",后端 Run 引擎不动,插件只做工具宿主)

## 背景与目标

插件现有 15 个渠道工具(readPage/findInPage 的 ref+snapshotId 闭环、click/fillInput、
navigate、标签页、listRequests/readRequest、fetchWithSession、batch)。对照业界
(nanobrowser 20 actions、browser-use 25 actions、Chrome DevTools MCP、Claude in Chrome、
Playwright MCP)后,差距集中在:无滚动、无键盘、无下拉选择、无等待谓词、无控制台回读、
无法切换已开标签、交互后不回传新快照。

目标:补齐这批"业界标配",schema 语义对齐成熟实现;**不改**现有 ref/snapshotId 协议,
**不加**权限(manifest 现有 tabs/scripting/storage 够用),**不引入** CDP(debugger)。

## 参考来源

- nanobrowser(MV3 同形态,MIT License):`chrome-extension/src/background/agent/actions/`
  的 schemas.ts + builder.ts —— scroll_to_percent(0–100 + 元素内)、previous/next_page
  (边界检查)、scroll_to_text(第 n 次出现)、send_keys、get_dropdown_options /
  select_dropdown_option(精确文本匹配两步式)、wait。已克隆至
  `/Users/zhanglinlin/Downloads/工作区/nanobrowser` 供对照。
- browser-use:scroll `pages: 0.5–10`、input `clear` 默认 true 等参数语义。
- Chrome DevTools MCP:交互工具的 `includeSnapshot` 惯例、`console_messages` 分页/类型过滤。
- 本项目自有:STALE 快照失效判定、sendToTab 重试/超时、wrapUntrusted 防注入包装,全部复用。

## 新增工具(8 个)+ 增强(2 个)

### content script 侧(src/content/index.js,新增 dispatch case)

1. **scroll** — 合一工具,优先级 `text` > `percent` > `pages`:
   - `text`+`nth?`:滚到第 n 次出现(TreeWalker 可见文本,scrollIntoView center);
   - `percent: 0–100`:滚到文档/元素高度百分比(clamp);
   - `down(默认 true)`+`pages: 0.5–10(默认 1)`:按屏翻,带顶部/底部边界判定;
   - `ref`+`snapshotId?`:在指定元素容器内滚(不可滚则报错)。
   返回所在百分比与 atTop/atBottom。
2. **pressKey** — `keys`(如 `Enter`、`Control+Shift+T`、`PageDown`),可选
   `ref`+`snapshotId` 先 focus;组合键解析为 KeyboardEvent keydown/keyup。
   说明里注明:合成事件不触发剪贴板与表单原生提交,此类场景改用 fillInput+click。
3. **hover** — `ref`+`snapshotId`,按元素中心坐标派发 pointer/mouse 事件序列。
4. **dropdownOptions** — `ref`+`snapshotId`,原生 `<select>` 的选项列表
   (`{index, value, text, selected}`);非 select 明确报错并提示自定义组件走 click+findInPage。
5. **selectDropdownOption** — `ref`+`snapshotId`+`text`:**精确文本匹配**(回退精确 value),
   设置后派发 input+change;未命中时报错并列出全部可选文本。
6. **waitFor** — `text`(出现)/`textGone`(消失)/`seconds`(≤10)三选一,
   `timeout` 默认 10s 上限 18s,轮询 300ms;超时抛错让模型换策略。
   browserTools 的 TAB_TIMEOUT_OVERRIDES 给 waitFor: 20000。
7. **getConsole(消息)** — content script 维护 consoleLog 环形缓冲(500 条,
   `{ts, level, text≤500}`),按 `types/limit/since` 过滤返回。
8. **includeSnapshot 增强(click/fillInput)** — 可选参数 `includeSnapshot: bool`
   (默认 false):执行后立即重收集 INTERACTIVE 前 30 个可见元素并 commitSnapshot,
   响应携带新 snapshotId + 紧凑列表,省一次 readPage 往返。

### MAIN world(src/content/consolepatch.js,新文件)

包一层 console(log/info/warn/error/debug)+ window error + unhandledrejection,
每条经 window.postMessage(`source: 'agenthub-console'`)推给 content script;
content script 加载时发 hello,MAIN 侧 flush 启动前的缓冲(覆盖 document_start 早期日志)。
manifest.json 增加该 content_script 条目;browserTools 的 consoleMessages 工具执行前
先 `chrome.scripting.executeScript` 幂等注入(覆盖装插件前已打开的页面)。

### background 侧(仅 browserTools.js,无需 content script)

9. **switchTab** — `tabId` + `bringToFront?(默认 true)`:chrome.tabs.update active
   + windows.update focused。补齐"切到已开标签"能力(nanobrowser switch_tab)。

### 注册面

- 全部走现有 `defineClientTool`(`capabilitiesVersion` 随 browserTools.js 哈希自动升级,
  package.json 版本 0.2.3 → 0.3.0);
- 新工具自动可入 batch(handlers 表统一分发),batch 描述无需改;
- 确认策略沿用 confirmPolicy(默认不弹;本批无新增敏感动作,evaluateScript 刻意不做)。

## 错误与边界

- ref 失效:复用 STALE 文案与签名校验,模型会重新 readPage;
- scroll 元素不可滚 / select 非 SELECT / waitFor 超时:全部抛带"下一步怎么办"的错误;
- 合成键盘事件的系统级限制(剪贴板、原生提交)写进工具描述,引导模型绕行;
- consolepatch 对 chrome:// 等不可注入页面:注入失败被捕获,getConsole 走 sendToTab
  的「页面类型不支持」通道。

## 验证

- `npm run build`(crxjs)通过;
- 手验路径:加载 dist → readPage → scroll(percent/pages/text)→ pressKey(Enter)→
  dropdownOptions → selectDropdownOption → waitFor → consoleMessages → switchTab,
  以及 batch 组合 `[{click includeSnapshot},{getPageContent}]`。
