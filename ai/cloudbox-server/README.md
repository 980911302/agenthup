# cloudbox-server —— 云电脑节点的独立 MCP server

把「操作浏览器」和「操作桌面」做成可通过 streamable HTTP 消费的工具集,让 agent 在**云端的
Chromium / 桌面上**干活,而不是占用用户自己的浏览器。主应用作为 MCP client 消费,
工具名统一 `vm` 前缀。

## 为什么是 MCP,不是另造一套 REST

仓库里已经有同构的先例:`ai/tool-mcp-server`。主应用侧只要在 `ai_mcp_server` 插一行,
`DynamicMcpService.connectAll` 就会建会话、同步 `ai_tool`、进 `ToolCallbackRegistry`——
云电脑不需要任何核心改动。REST 只有在「agent 不在平台里跑」时才需要。

## 与 tool-mcp-server 的分工(重要)

| | tool-mcp-server | cloudbox-server |
|---|---|---|
| 工具 | `bash` / `read` / `write` / `edit` / `grep` / `find` / `ls` / `captureScreenshot` | `vm*` 浏览器 8 + 桌面 4 |
| 工作区端点 | `/ws/*`(tree/file/download/upload…) | 无,复用上面那套 |
| 默认端口 | 8090 | **8091** |

两个进程部署在**同一台云主机**、指向**同一个** `ruoyi.ai.tool.workspace-root`:

- 截图产物落在同一会话的 `outputs/`,工作区抽屉(经 tool-mcp-server 的 `/ws`)直接可见,
  前端零改动;
- 工具名不重叠,不会在 `ai_tool.tool_code` 上把插件的渠道工具顶掉。

## 工具清单

### 浏览器(CDP,8 个)

| 工具 | 说明 |
|---|---|
| `vmNavigate` | 打开网址,等 `loadEventFired`(超时不直接判失败,返回 `loaded=false`) |
| `vmClick` | 优先 selector(滚到视口中央 + 真实鼠标事件),退化为 x/y |
| `vmFill` | 聚焦 + 清空 + `Input.insertText`(触发 input/change,受控组件才认) |
| `vmReadPage` | 整页/元素文本,或 `outerHTML`;超长保留头尾 |
| `vmScreenshot` | 截图写 `outputs/`,支持整页 |
| `vmScroll` | 滚轮,返回新位置 |
| `vmKey` | Enter/Tab/Escape/方向键/单字符/`Control+a` 组合 |
| `vmWaitFor` | 等元素 visible / present / gone |

### 桌面(xdotool + scrot,4 个)

| 工具 | 说明 |
|---|---|
| `vmDesktopScreenshot` | 整屏截图写 `outputs/` |
| `vmDesktopClick` | 屏幕坐标点击 |
| `vmDesktopType` | 键盘输入(仅 ASCII,xdotool 对中文会丢字) |
| `vmDesktopKey` | 原生快捷键,如 `alt+Tab` |

## 为什么全部带 `vm` 前缀

浏览器插件已经把 `click` / `navigate` / `readPage` / `scroll` / `pressKey` / `waitFor` /
`fillInput` / `screenshotTab` 注册为**渠道工具**。`ai_tool.tool_code` 是唯一键、
Registry 是 last-write-wins —— 同名会静默互相覆盖,线上表现是「模型调 click,
打到了另一套执行体」。`GuiToolBeansTest#noToolNameCollidesWithExtensionChannelTools`
把这条焊死了,加新工具时别再犯。

## 前置:让 Chromium 带调试端口起来

cloudbox 不自带浏览器,它连一个已经开好的 CDP 端点。注意 Debian 的
`/usr/bin/chromium` 是个 **shell 启动器**,会把 `--remote-debugging-port` 吞掉
(`DevToolsActivePort` 根本不生成)—— 必须直接调真实二进制:

```bash
#!/bin/bash
export DISPLAY=:1
exec /usr/lib/chromium/chromium \
  --remote-debugging-port=9222 \
  --remote-allow-origins=* \
  --no-first-run --no-default-browser-check --disable-gpu \
  --user-data-dir=/data/workspace/.chrome-cdp \
  --window-size=1280,800 about:blank
```

验证:`curl -s http://127.0.0.1:9222/json/version` 要能拿到 `webSocketDebuggerUrl`。

## 构建 / 启动

```bash
# 必须带 -am:依赖 ruoyi-system 源码
mvn package -pl ai/cloudbox-server -am -DskipTests

java -jar ai/cloudbox-server/target/cloudbox-server.jar

# 开发态
mvn -pl ai/cloudbox-server spring-boot:run
```

端口默认 **8091**,端点 **/mcp**(streamable HTTP:initialize/消息统一 POST 到该路径,
另用 GET 建 SSE 流)。

## 配置

| 键 | 默认 | 说明 |
|---|---|---|
| `server.port` | 8091 | 监听端口 |
| `ruoyi.ai.cloudbox.server.endpoint` | `/mcp` | MCP 端点 |
| `ruoyi.ai.cloudbox.server.max-concurrency` | 1 | GUI 操作并发上限,**默认串行** |
| `ruoyi.ai.cloudbox.server.request-timeout-seconds` | 120 | 服务端单次调用超时 |
| `ruoyi.ai.cloudbox.server.workspace-key` | `_shared` | 无 `_workspaceKey` 时的回退键 |
| `ruoyi.ai.cloudbox.browser.cdp-url` | `http://127.0.0.1:9222` | CDP HTTP 端点 |
| `ruoyi.ai.cloudbox.browser.navigate-timeout-ms` | 25000 | 导航等 load 的上限 |
| `ruoyi.ai.cloudbox.browser.viewport-width/height` | 1280/800 | 固定视口,保证坐标可复现 |
| `ruoyi.ai.cloudbox.browser.read-max-chars` | 20000 | `vmReadPage` 截断 |
| `ruoyi.ai.cloudbox.desktop.enabled` | true | 无 X11 的节点关掉 |
| `ruoyi.ai.cloudbox.desktop.display` | `:1` | 只给 xdotool/scrot 用 |
| `ruoyi.ai.cloudbox.desktop.control-lock-file` | 空 | 人接管期间拒绝 agent 输入 |
| `ruoyi.ai.tool.workspace-root` | `./agent-java/ai/workspace` | 必须与 tool-mcp-server 一致 |

## 超时矩阵(集成时最重要)

| 边界 | 值 | 谁控制 | 后果 |
|---|---|---|---|
| 导航等 load | 25s | `browser.navigate-timeout-ms` | 超时返回 `loaded=false`,**不判失败** |
| 单次动作 | 15s | `browser.action-timeout-ms` | CDP 往返超时,报明确原因 |
| `vmWaitFor` | 默认 10s | 工具参数 `timeoutMs` | 超时报「未达到 X 状态」 |
| 服务端单次调用 | 120s | `server.request-timeout-seconds` | 服务端自己掐断 |
| **主应用 MCP client** | **60s(SDK 默认)** | `ruoyi.ai.tool.mcp-request-timeout-ms` | **小于工具耗时时先在主应用侧被掐断** |

> ⚠️ 导航 25s 是刻意压在 60s 之下的。若把 `navigate-timeout-ms` 调到 60s 以上,
> 必须同步把 `ai_mcp_server` 对应行的 `mcp-request-timeout-ms` 提到更大值,
> 否则模型只会看到「调用超时」,拿不到「页面已加载到哪一步」的上下文。

## 桌面控制锁(可选)

`desktop.control-lock-file` 指向一个文本文件,内容形如 `human OWNER <epoch秒>`。
文件新鲜(≤ `control-lock-seconds`,默认 30s)时说明有人正在操作桌面,
`vmDesktop*` 一律拒绝并给出中文原因;人离开后自动恢复。

语义与 instabox 的 `instabox-computer-use-proxy` 同源,但本模块**不依赖 instabox** ——
其他环境留空即关闭。

## 接入主应用

```bash
# 1. 建库行
mysql ... < sql/patches/ai_cloudbox_server_demo.sql

# 2. 重启主应用(或等 30s 的装配缓存刷新),ai_tool 里应出现 12 个 vm* 工具
#    tool_type=2(MCP),mcp_server_id 指向上面那行
```

云电脑工具名与本地/插件工具**不冲突**,所以 `ruoyi.ai.tool.exec-tools-mode` 保持
`local` 即可,不需要像 tool-mcp-server 那样切 `mcp`。

## 实时画面与远程输入(`/live`,给 desktop 面板用)

与 `/mcp` 并存,同一端口。**只给"人看/人操作"用,不进模型上下文** —— 模型要页面内容
应该调 `vmReadPage`,而不是拿一张图。

| 端点 | 说明 |
|---|---|
| `GET /live/state` | 浏览器是否在线、当前 URL/标题、视口与桌面分辨率 |
| `GET /live/screen?source=browser\|window\|desktop` | 一帧画面(JPEG/PNG,`no-store`) |
| `GET /live/activity?after=<seq>` | agent 最近的动作(落点/按键/滚动/导航…),面板据此画光标动画 |
| `POST /live/input` | 把人的一次操作转成云电脑上的输入 |

`/live/input` 的 body:

```json
{"type":"click","x":100,"y":200,"button":"left","source":"browser"}
{"type":"mousedown|mousemove|mouseup","x":..,"y":..,"buttons":1}
{"type":"mousemove","x":..,"y":..,"buttons":0}  // 悬停:没按下也要发,页面 :hover / 光标形状才活
{"type":"wheel","deltaY":240}
{"type":"key","key":"Control+a"}
{"type":"type","text":"要输入的文字"}
{"type":"contextmenu","x":..,"y":..}          // 仅浏览器档,返回 {pageMenu: bool}
{"type":"back|forward|reload"}               // 仅浏览器档,走导航历史 / Page.reload
{"type":"copy"}                              // 仅浏览器档,返回 {text: 选中的文字}
{"type":"cursor","x":..,"y":..}               // 仅浏览器档,返回 {cursor: "pointer"} 等关键字
```

`source` 三档(与 `/live/screen` 对应):

| source | 画面 | 输入 | 适用 |
|---|---|---|---|
| `window` | 浏览器窗口的 X11 区域截图(含标签栏/地址栏/原生菜单) | xdotool,坐标以窗口左上角为原点,服务端加窗口偏移 | **默认**:右键是 Chromium 的真右键,能选文字 |
| `browser` | CDP screencast,只有网页内容 | CDP `Input.dispatchMouseEvent` | 最快,但浏览器自己的 UI 与原生菜单不在画面里 |
| `desktop` | 整块屏幕 | xdotool,屏幕坐标 | 要看别的窗口 / 原生弹窗 |

`window` 档的窗口矩形由 `xdotool search --class chromium` + `getwindowgeometry` 取,
`/live/state` 的 `window` 字段里给面板(`enabled=false` 表示找不到窗口,面板据此退回 `browser`)。
截屏用「整屏 + `scrot -a` 区域裁剪」而不是 `scrot -u`:原生右键菜单是独立弹层,
按窗口截会漏掉它 —— 而这一档存在的理由就是它。

- **悬停必须发,而且要合并**:面板没按下时也在发 `mousemove`(buttons=0),否则 CSS `:hover`、
  链接手型、悬停展开的菜单全都是死的,手感就是「在一块会动的图上划鼠标」。发送侧同一时刻
  只允许一个在途请求,期间只保留最新位置(noVNC 的 `_handleMouseMove`、Guacamole 的
  `Mouse.js` 也是每次移动都发,只在发送侧节流)。
- **光标形状靠 `cursor` 类型问**:CDP screencast 的帧里**不含鼠标指针**(scrot 也没开 `-p`),
  所以「鼠标下面是什么」只能由面板把本机光标换成页面元素的计算样式(手型/竖线/箭头)。
  面板只在指针停 120ms 后探一次,且只认白名单关键字(不认 `url(...)`,免得替页面发外链请求);
  旧版节点回 400 时面板自动关掉这条探测。
- **右键就用真右键**:面板不再自绘菜单。`window` 档下右键走 xdotool,Chromium 的原生菜单
  直接出现在画面里;`contextmenu` 这个类型只为兼容旧面板保留(旧面板用它探测页面有没有
  自己的菜单),新面板不再发它。
- **别给 xdotool 加 `--sync`**:原生菜单一开就抓住指针,之后的 warp 被重定向,`--sync`
  会一直等到超时 —— 面板上表现成「右键之后鼠标卡住、菜单项点不动」。X 请求本身保序,
  同一个 xdotool 进程里 move 在前、按键在后就够。
- **桌面档的按下/抬起/滚轮先移到 (x,y)**:xdotool 的 mousedown/mouseup/click 落在
  「鼠标此刻所在处」,不先移过去,面板上点哪儿都会按在鼠标上一次停留的地方。
- **接上先 `wake()` 一次,否则悬停会变成「几秒一动」**:Chromium 对不可见/最小化的页面会把
  `Input.dispatchMouseEvent` 的派发拖到几秒之后(实测最小化后一次 `mousemove` 从 8ms 变成
  5s,点击却不受影响,所以只坏悬停/拖动)。`BrowserSession.wake()` 在连上时发
  `Page.bringToFront` + `Emulation.setFocusEmulationEnabled` + `Page.setWebLifecycleState(active)`;
  另外单次派发超过 800ms 会就地再激活一次(窗口在使用中被最小化的情形)。
- **出错时回 400 + `{"error": "中文原因"}`**(`LiveErrorAdvice`),面板底栏直接显示。

`source=desktop` 时走 xdotool(X11 原生界面),否则走 CDP。坐标一律按**视口像素**,
由前端把 `<img>` 上的位置折算过来。

`/live/activity` 返回 `{stream, seq, now, actions}`,每条动作形如
`{"seq":12,"at":…,"source":"browser","type":"click","x":640,"y":420,"label":"登录"}`
(`type`:click / fill / scroll / key / type / navigate / read / wait / screenshot)。

- **为什么要有它**:画面隔一会儿才换一张,两张之间 agent 点了哪儿图上看不出来,人只会觉得
  「画面自己跳了」。面板拿到落点后先在旧画面上演一遍「光标移过去 → 按下」,再换新画面。
- **只记 agent**:记录点在 MCP 边界(`McpCloudboxBootstrap.invoke`,并发闸之内),
  不在 `BrowserSession` —— 后者的 mouseClick 也被 `/live/input` 复用,在那里记会把人的点击
  回显成 agent 的。拿不到许可、执行失败的调用不记。
- **不记输入原文**:`fill` / `type` 只给字数。密码框在截图上是圆点,原文却会经这个无鉴权端点流出。
- **纯内存环形缓冲**(64 条),进程重启即清空;`stream` 变了说明重启过,面板据此重对游标。
  不带 `after` 时只回最新一条(面板首次打开用它把光标摆回原位,不重演积压)。
- 旧版节点没有这个端点(404):面板降级为只画人自己的点击,每 30 秒再探一次,节点升级后自动恢复。

> **`Unexpected token '<'` 是怎么回事**:前端请求 `/live/*` 却拿到了 `index.html`(SPA 回退)。
> 说明 nginx 少了 `location /cloudbox/` 转发,见 `deploy/nginx-cloudbox.conf`。

> **CDP 发送必须串行**:JDK 的 `WebSocket` 在上一帧没写完时再 `sendText` 会抛
> `Send pending` 且不排队。面板轮询画面/状态与用户点击是并发的,不串行就会出现
> "键盘鼠标时灵时不灵"。

## 部署到云主机

见 [`deploy/README.md`](deploy/README.md):三个 systemd 单元 + nginx 片段,
以及"把 exec-tools-mode 切到 mcp"之后主应用该配哪三个键。

## 自测

```bash
mvn test -pl ai/cloudbox-server -am -Dtest='BrowserToolsTest,GuiToolBeansTest' \
  -Dsurefire.failIfNoSpecifiedTests=false
```

- `BrowserToolsTest`:8 个工具名 + schema 合法 + 与插件名不冲突 + 截断/按键解析。
- `GuiToolBeansTest`:桌面组开关、12/8 个装配、命名无冲突。

## 已知限制(v1)

- **单页面单会话**:整个进程共用一张页面。要并发必须先做多 context 隔离,
  不是把 `max-concurrency` 调大。
- **截图像素不回传**:只返回工作区路径。要让模型真正「看见」,需走附件通道
  (与 `captureScreenshot` 的现状一致)。
- **`vmDesktopType` 只支持 ASCII**:`xdotool type` 依赖键盘布局,中文/emoji 会静默丢字。
  这类内容请走 `vmFill`(CDP 的 `insertText` 没有这个问题)。
- **没有地址栏/下载管理**:文件下载落在 Chromium 的默认下载目录,不在工作区。
  需要落盘请在页面里用 JS 取内容再 `write`。
- **无鉴权**:与 tool-mcp-server 一致,靠 ZeroTier 隔离。**不要**把 8091 发布到公网。
