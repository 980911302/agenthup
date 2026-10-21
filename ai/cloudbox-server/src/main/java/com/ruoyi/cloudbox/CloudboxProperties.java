package com.ruoyi.cloudbox;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 云电脑节点的配置(前缀 {@code ruoyi.ai.cloudbox})。
 *
 * <p>分成三段,对应三条独立的失败边界:
 * <ul>
 *   <li>{@code server.*} —— MCP 传输与并发闸(挂不上端点 = 主应用连不到)</li>
 *   <li>{@code browser.*} —— CDP 连接与超时(Chromium 没起 = 工具全废)</li>
 *   <li>{@code desktop.*} —— X11 工具链(没装 xdotool/scrot = 桌面组不可用)</li>
 * </ul>
 *
 * <p>工作区根不在这里:沿用 {@code ruoyi.ai.tool.workspace-root}
 * (见 {@link com.ruoyi.system.tool.AiToolProperties}),保证截图产物与
 * tool-mcp-server 的 {@code /ws} 抽屉落在同一目录。
 */
@ConfigurationProperties(prefix = "ruoyi.ai.cloudbox")
public class CloudboxProperties
{
    private Server server = new Server();
    private Browser browser = new Browser();
    private Desktop desktop = new Desktop();

    public Server getServer()
    {
        return server;
    }

    public void setServer(Server server)
    {
        this.server = server;
    }

    public Browser getBrowser()
    {
        return browser;
    }

    public void setBrowser(Browser browser)
    {
        this.browser = browser;
    }

    public Desktop getDesktop()
    {
        return desktop;
    }

    public void setDesktop(Desktop desktop)
    {
        this.desktop = desktop;
    }

    public static class Server
    {
        /** MCP 端点路径(streamable HTTP:同一路径承接 initialize/消息 POST 与 SSE GET) */
        private String endpoint = "/mcp";

        /**
         * GUI 操作并发上限,默认 1(串行)。
         *
         * <p>浏览器只有一张页面、桌面只有一块屏:并发调 navigate 与 click 会互相踩。
         * 要提并发得先做多页面/多会话隔离,不是简单调大这个数。
         */
        private int maxConcurrency = 1;

        /** 服务端单次工具调用的处理超时(秒)。必须 ≤ 主应用 MCP client 的请求超时。 */
        private long requestTimeoutSeconds = 120L;

        /** SSE 保活间隔秒数:压住链路上常见的 60s 空闲超时 */
        private int keepAliveSeconds = 30;

        /** 无 {@code _workspaceKey} 时的回退工作区键,与 tool-mcp-server 同名同义 */
        private String workspaceKey = "_shared";

        public String getEndpoint()
        {
            return endpoint;
        }

        public void setEndpoint(String endpoint)
        {
            this.endpoint = endpoint;
        }

        public int getMaxConcurrency()
        {
            return maxConcurrency;
        }

        public void setMaxConcurrency(int maxConcurrency)
        {
            this.maxConcurrency = maxConcurrency;
        }

        public long getRequestTimeoutSeconds()
        {
            return requestTimeoutSeconds;
        }

        public void setRequestTimeoutSeconds(long requestTimeoutSeconds)
        {
            this.requestTimeoutSeconds = requestTimeoutSeconds;
        }

        public int getKeepAliveSeconds()
        {
            return keepAliveSeconds;
        }

        public void setKeepAliveSeconds(int keepAliveSeconds)
        {
            this.keepAliveSeconds = keepAliveSeconds;
        }

        public String getWorkspaceKey()
        {
            return workspaceKey;
        }

        public void setWorkspaceKey(String workspaceKey)
        {
            this.workspaceKey = workspaceKey;
        }
    }

    public static class Browser
    {
        /** Chromium 的 CDP HTTP 端点(启动参数 --remote-debugging-port 的端口) */
        private String cdpUrl = "http://127.0.0.1:9222";

        /** 建 WebSocket 连接的超时。留短一点:连不上说明 Chromium 没起,没必要等 */
        private long connectTimeoutMs = 5000L;

        /**
         * 导航等 load 事件的上限。
         *
         * <p>必须显著小于主应用 {@code ruoyi.ai.tool.mcp-request-timeout-ms}(默认 60000),
         * 否则长页面会先在主应用侧被掐断,模型只看到「调用超时」,拿不到页面已加载到哪一步。
         */
        private long navigateTimeoutMs = 25000L;

        /** 单次动作(click/fill/eval)的 CDP 往返超时 */
        private long actionTimeoutMs = 15000L;

        private int viewportWidth = 1280;
        private int viewportHeight = 800;

        /** vmReadPage 默认截断字符数 */
        private int readMaxChars = 20000;

        public String getCdpUrl()
        {
            return cdpUrl;
        }

        public void setCdpUrl(String cdpUrl)
        {
            this.cdpUrl = cdpUrl;
        }

        public long getConnectTimeoutMs()
        {
            return connectTimeoutMs;
        }

        public void setConnectTimeoutMs(long connectTimeoutMs)
        {
            this.connectTimeoutMs = connectTimeoutMs;
        }

        public long getNavigateTimeoutMs()
        {
            return navigateTimeoutMs;
        }

        public void setNavigateTimeoutMs(long navigateTimeoutMs)
        {
            this.navigateTimeoutMs = navigateTimeoutMs;
        }

        public long getActionTimeoutMs()
        {
            return actionTimeoutMs;
        }

        public void setActionTimeoutMs(long actionTimeoutMs)
        {
            this.actionTimeoutMs = actionTimeoutMs;
        }

        public int getViewportWidth()
        {
            return viewportWidth;
        }

        public void setViewportWidth(int viewportWidth)
        {
            this.viewportWidth = viewportWidth;
        }

        public int getViewportHeight()
        {
            return viewportHeight;
        }

        public void setViewportHeight(int viewportHeight)
        {
            this.viewportHeight = viewportHeight;
        }

        public int getReadMaxChars()
        {
            return readMaxChars;
        }

        public void setReadMaxChars(int readMaxChars)
        {
            this.readMaxChars = readMaxChars;
        }
    }

    public static class Desktop
    {
        /** 桌面组开关:没有 X11 的节点关掉,免得工具被调用才报错 */
        private boolean enabled = true;

        /** X display,如 {@code :1}。CDP 那套不需要,只有 xdotool/scrot 用 */
        private String display = ":1";

        private String scrotBin = "scrot";
        private String xdotoolBin = "xdotool";

        /**
         * 桌面控制锁文件(可选)。内容形如 {@code human OWNER <epoch秒>},
         * 文件新鲜(≤ {@link #controlLockSeconds})时说明有人正在操作桌面,
         * 此时拒绝 agent 的输入,避免两边抢鼠标。
         *
         * <p>留空关闭。语义与 instabox 的 instabox-computer-use-proxy 同源,
         * 但本模块不依赖 instabox —— 其他环境不配即可。
         */
        private String controlLockFile = "";

        /** 控制锁的陈旧阈值(秒),超过视为「人已离开、交还给 agent」 */
        private int controlLockSeconds = 30;

        private long screenshotTimeoutMs = 15000L;

        public boolean isEnabled()
        {
            return enabled;
        }

        public void setEnabled(boolean enabled)
        {
            this.enabled = enabled;
        }

        public String getDisplay()
        {
            return display;
        }

        public void setDisplay(String display)
        {
            this.display = display;
        }

        public String getScrotBin()
        {
            return scrotBin;
        }

        public void setScrotBin(String scrotBin)
        {
            this.scrotBin = scrotBin;
        }

        public String getXdotoolBin()
        {
            return xdotoolBin;
        }

        public void setXdotoolBin(String xdotoolBin)
        {
            this.xdotoolBin = xdotoolBin;
        }

        public String getControlLockFile()
        {
            return controlLockFile;
        }

        public void setControlLockFile(String controlLockFile)
        {
            this.controlLockFile = controlLockFile;
        }

        public int getControlLockSeconds()
        {
            return controlLockSeconds;
        }

        public void setControlLockSeconds(int controlLockSeconds)
        {
            this.controlLockSeconds = controlLockSeconds;
        }

        public long getScreenshotTimeoutMs()
        {
            return screenshotTimeoutMs;
        }

        public void setScreenshotTimeoutMs(long screenshotTimeoutMs)
        {
            this.screenshotTimeoutMs = screenshotTimeoutMs;
        }
    }
}
