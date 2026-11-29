# 部署到云主机

三个 systemd 单元 + 一个启动脚本 + 一段 nginx。装完之后,主应用只要在
`ai_mcp_server` 里插两行就能用。

## 组成

| 文件 | 装到 | 作用 |
|---|---|---|
| `tool-mcp-server.service` | `/etc/systemd/system/` | 8090:bash / 文件 / 截图 + `/ws` 工作区端点 |
| `cloudbox-server.service` | `/etc/systemd/system/` | 8091:`vm*` 浏览器与桌面工具 + `/live/*` 实时画面 |
| `cloudbox-xvfb.service` | `/etc/systemd/system/` | X11 `:1`(Chromium / scrot / xdotool 依赖;节点重启后必须自动拉起) |
| `cloudbox-chromium.service` | `/etc/systemd/system/` | 9222:带 CDP 的 Chromium |
| `start-chrome.sh` | `/data/home/cloudbox/` | Chromium 启动脚本(见下文的二进制坑) |
| `nginx-cloudbox.conf` | 前端 nginx 的 server 块 | `/cloudbox/` 同源代理 |

## 前置

```bash
sudo apt-get install -y openjdk-21-jre-headless chromium xvfb openbox \
                        xdotool scrot x11-utils fonts-noto-cjk
```

- `fonts-noto-cjk` 不能省:缺中文字体时网页里所有中文都是方块,截图自检等于瞎看。
- 桌面(`:1`)由 instabox / 宿主环境提供时不用装 xvfb;无桌面的纯 headless 节点
  把 `ruoyi.ai.cloudbox.desktop.enabled` 设 false,浏览器工具照常可用。

## 安装

```bash
# 1. 放 jar
scp ai/tool-mcp-server/target/tool-mcp-server.jar   <node>:/data/home/
scp ai/cloudbox-server/target/cloudbox-server.jar   <node>:/data/home/

# 2. 放启动脚本
ssh <node> 'mkdir -p /data/home/cloudbox'
scp ai/cloudbox-server/deploy/start-chrome.sh <node>:/data/home/cloudbox/
ssh <node> 'chmod +x /data/home/cloudbox/start-chrome.sh'

# 3. 装单元并启动
scp ai/cloudbox-server/deploy/*.service <node>:/tmp/
ssh <node> 'sudo mv /tmp/*.service /etc/systemd/system/ && \
            sudo systemctl daemon-reload && \
            sudo systemctl enable --now cloudbox-xvfb tool-mcp-server cloudbox-server cloudbox-chromium'
```

通过 ZeroTier 接入时，在节点的 `/etc/agenthub/cloudbox.env` 设置
`SERVER_ADDRESS=10.72.121.4`（按节点实际 IP 调整），然后启动或重启两个 MCP 服务。
两个服务会在该内网地址监听，Chromium 调试端口继续使用本机回环地址。
Instabox 已提供 X11 `:1` 时，直接使用该显示，跳过 `cloudbox-xvfb` 单元。

## 把虚拟屏撑到窗口大小(面板「窗口」档的前提)

`/live/screen?source=window` 截的是浏览器窗口,而 Xvnc 给的虚拟屏默认往往比窗口小
(现网那台:屏 900x620、窗口 1280x800)—— 窗口被裁掉一截,面板里只能看到左上角,
右键菜单也可能落在屏幕外。

```bash
scp ai/cloudbox-server/deploy/fit-window.sh <node>:/data/home/cloudbox/
ssh <node> 'chmod +x /data/home/cloudbox/fit-window.sh'
scp ai/cloudbox-server/deploy/systemd/cloudbox-chromium.service.d-10-fit-window.conf \
    <node>:/tmp/10-fit-window.conf
ssh <node> 'sudo mkdir -p /etc/systemd/system/cloudbox-chromium.service.d && \
            sudo mv /tmp/10-fit-window.conf /etc/systemd/system/cloudbox-chromium.service.d/ && \
            sudo systemctl daemon-reload && sudo systemctl restart cloudbox-chromium'
```

脚本做的事:`xrandr --output VNC-0 --mode 1280x800`(模式名/输出名按节点实际情况改),
再把 Chromium 窗口摆到 (0,0)、尺寸 1280x773(留出上方 27px 的 WM 标题条)。
装完 `curl <node>:8091/live/state`,里面的 `window.width/height` 应该就是 1280x773。

## 验证

```bash
curl -s http://<node>:8090/mcp -o /dev/null -w '%{http_code}\n'   # 400 正常(无会话的裸 POST)
curl -s http://<node>:8091/live/state                              # {"browser":{"online":true,...}}
curl -s http://<node>:8091/live/system                             # CPU、内存、磁盘、负载、网速、在线时长
curl -s http://<node>:9222/json/version | head -3                  # 有 webSocketDebuggerUrl
curl -s 'http://<node>:8090/ws/tree?workspaceKey=_shared'          # 工作区目录树
```

## 接到主应用

`sql/patches/ai_cloudbox_exec_on_node.sql` 新建或更新两条 `ai_mcp_server` 记录，默认使用
`10.72.121.4`。部署到其他节点时，可在同一 SQL 会话中先设置
`@cloudbox_origin` 和 `@workspace_origin`。

| server_code | endpoint | 说明 |
|---|---|---|
| `cloudbox-server` | `http://<node>:8091/mcp` | `vm*` 12 个工具 |
| `builtin-exec-server` | `http://<node>:8090/mcp` | bash / 文件 / 截图 |

要让 agent 的 shell 也跑在这台机器上(而不是主应用容器里),再加三个配置:

```yaml
ruoyi.ai.tool.exec-tools-mode: mcp
ruoyi.ai.tool.remote-workspace-base-url: http://<node>:8090
ruoyi.ai.tool.mcp-request-timeout-ms: 600000   # ≥ 远端 bash 上限,否则长命令被 client 先掐断
```

> **踩过的坑**:`builtin-exec-server` 那行如果 `del_flag=2`(软删除),光把 `status`
> 改成 0 也不会被选中 —— 启动日志里 `启用数量` 会少一个,而 `ai_tool` 里那 8 个工具
> 仍是本地 `tool_type=1`。查的时候要连 `del_flag` 一起看。

## 回滚

```bash
# 主应用侧改回本地执行
ruoyi.ai.tool.exec-tools-mode: local
ruoyi.ai.tool.remote-workspace-base-url: (留空)
```

注意:切到远端后,抽屉读的是节点上的 `/data/workspace/<sessionId>`,**旧会话的文件还在
主应用本机**,切回来才看得见。
