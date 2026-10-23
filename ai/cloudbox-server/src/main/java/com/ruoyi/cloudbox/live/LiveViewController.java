package com.ruoyi.cloudbox.live;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.cloudbox.CloudboxProperties;
import com.ruoyi.cloudbox.browser.BrowserSession;
import com.ruoyi.cloudbox.desktop.DesktopTools;
import com.ruoyi.common.exception.ServiceException;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * 「云电脑」实时画面 + 远程输入:给 desktop 右侧面板用的 HTTP 端点。
 *
 * <p><b>为什么单独开 HTTP,而不是走 MCP</b>:MCP 是给模型用的工具通道(一次调用一个结果),
 * 而面板要的是「连续的画面 + 人手点一下就有反馈」的连续交互。两者语义不同,
 * 硬塞进 MCP 只会让模型看到一堆它不需要的画面。
 *
 * <p><b>画面两条路</b>:浏览器档优先走 {@code /live/stream}(screencast 推流,见
 * {@link BrowserScreencast});桌面档(scrot)与旧面板仍轮询 {@code /live/screen}。
 *
 * <p><b>输入的地位</b>:{@code /live/input} 是人接管云电脑的入口 —— 与 agent 走同一套
 * CDP 事件(同一个 {@link BrowserSession}),所以人点出来的效果和模型调 {@code vmClick}
 * 完全一致。注意这会与 agent 抢鼠标:面板上应当由人决定何时接手。
 *
 * <p><b>CORS</b>:允许任意来源。理由:该端口只在 ZeroTier 内可达;加 CORS 是为了让
 * desktop 在没有 Vite 代理的打包环境下也能直接取图与控制。
 * 真要收紧,把它挪到 backend 代理后面即可(见 README)。
 */
@RestController
@RequestMapping("/live")
@CrossOrigin(origins = "*")
public class LiveViewController
{
    private static final Logger log = LoggerFactory.getLogger(LiveViewController.class);

    private final BrowserSession browserSession;
    private final DesktopTools desktopTools;
    private final CloudboxProperties props;
    private final LiveActivity activity;
    private final BrowserScreencast screencast;
    /** 云主机自身的资源指标(读 /proc,见 HostStats) */
    private final HostStats hostStats = new HostStats();

    public LiveViewController(BrowserSession browserSession, DesktopTools desktopTools,
                              CloudboxProperties props, LiveActivity activity,
                              BrowserScreencast screencast)
    {
        this.browserSession = browserSession;
        this.desktopTools = desktopTools;
        this.props = props;
        this.activity = activity;
        this.screencast = screencast;
    }

    /**
     * 面板顶部状态:在线与否、当前页面、分辨率。
     *
     * <p>Chromium 没起或 CDP 断开时返回 {@code online=false} + 中文原因,
     * 而不是 500 —— 面板要把这句话显示给用户,而不是变成一张空白图。
     */
    @GetMapping("/state")
    public Map<String, Object> state()
    {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("browser", describeBrowser());
        out.put("window", describeWindow());
        out.put("desktop", describeDesktop());
        out.put("stream", describeStream());
        return out;
    }

    /**
     * 云主机自己的资源指标:CPU、内存、磁盘、负载、网速、在线时长。
     *
     * <p>只给面板上的「状态卡片」用,不进模型上下文。第一次调用没有采样基准,CPU 与网速
     * 会先给 0/null(面板显示「—」),隔几百毫秒再取一次就是真实值。
     */
    @GetMapping("/system")
    public Map<String, Object> system()
    {
        return hostStats.sample();
    }

    /**
     * agent 最近的动作(点击落点、按键、滚动、导航……),面板据此在画面上演动画。
     *
     * <p>纯内存读,不碰 CDP —— 面板每秒要问一两次,不能每次都去打一趟浏览器。
     *
     * @param after 面板手里最后一条的 seq;缺省表示首次打开,只回最新一条
     */
    @GetMapping("/activity")
    public Map<String, Object> activity(@RequestParam(required = false, defaultValue = "-1") long after)
    {
        return activity.since(after);
    }

    /**
     * 浏览器画面的实时流:{@code multipart/x-mixed-replace} 的 MJPEG,{@code <img src>} 可直接播放,
     * 面板用 fetch 自己切帧(要能主动断开、能看状态码)。
     *
     * <p>同步写在请求线程上,一个观看者占一个线程直到断开 —— 观看者个位数,换来的是没有异步超时
     * 要配(Tomcat 的异步默认 30s 就掐)、断开即异常、线程随请求归还,泄漏不了。
     *
     * <p>状态码是面板的分流依据:404 = 节点不支持(或关了流)→ 一直轮询、隔一阵再探;
     * 503 = 浏览器此刻不在线或人数满了 → 先轮询、退避重试。
     */
    @GetMapping("/stream")
    public void stream(HttpServletRequest request, HttpServletResponse response) throws IOException
    {
        if (!props.getLive().isStreamEnabled())
        {
            // 与旧节点(没有这个端点)同一个表现:面板据此退回 /live/screen 轮询
            writeError(response, HttpServletResponse.SC_NOT_FOUND, "实时流未开启");
            return;
        }
        if ("HEAD".equalsIgnoreCase(request.getMethod()))
        {
            // HEAD 的响应体被容器丢弃:照常推流的话永远写不出错,这个线程就再也回不来了
            streamHeaders(response);
            return;
        }
        BrowserScreencast.Viewer viewer;
        try
        {
            viewer = screencast.join();
        }
        catch (ServiceException e)
        {
            log.debug("实时流开播失败: {}", e.getMessage());
            writeError(response, HttpServletResponse.SC_SERVICE_UNAVAILABLE, e.getMessage());
            return;
        }
        try (viewer)
        {
            streamHeaders(response);
            viewer.pumpTo(response.getOutputStream());
        }
        catch (IOException e)
        {
            // 对方关了面板 / 切了档 / 网络断了:正常收场。响应早已提交,往上抛只会多一条错误日志
            log.debug("实时流观看者断开: {}", e.getMessage());
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
        }
    }

    private static void streamHeaders(HttpServletResponse response)
    {
        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType(MjpegWriter.CONTENT_TYPE);
        // 实时画面绝不能进任何缓存层
        response.setHeader("Cache-Control", "no-store");
        // nginx:即使哪层忘了 proxy_buffering off,也逐帧放行(缓冲住就成了「几秒前的画面」)
        response.setHeader("X-Accel-Buffering", "no");
    }

    private static void writeError(HttpServletResponse response, int status, String message) throws IOException
    {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setHeader("Cache-Control", "no-store");
        response.getOutputStream().write(("{\"error\":" + JSONObject.toJSONString(message) + "}")
                .getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 一张画面。
     *
     * @param source browser(默认)| desktop
     */
    @GetMapping(value = "/screen", produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<byte[]> screen(
            @RequestParam(required = false, defaultValue = "browser") String source)
    {
        byte[] bytes;
        try
        {
            if ("desktop".equalsIgnoreCase(source))
            {
                bytes = desktopTools.screenshotBytes();
            }
            else if ("window".equalsIgnoreCase(source))
            {
                bytes = desktopTools.windowBytes();
            }
            else
            {
                bytes = browserSession.capture("jpeg", false, 72);
            }
        }
        catch (RuntimeException e)
        {
            log.debug("实时画面取图失败 source={}: {}", source, e.getMessage());
            // 以 JSON 正文回 503,面板据此显示错误而不是破图
            return ResponseEntity.status(503)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(("{\"error\":" + JSONObject.toJSONString(e.getMessage()) + "}")
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        return ResponseEntity.ok()
                // 实时画面绝不能进任何缓存层,否则面板看起来"卡住不动"
                .cacheControl(CacheControl.noStore())
                .contentType("browser".equalsIgnoreCase(source)
                        ? MediaType.IMAGE_JPEG : MediaType.IMAGE_PNG)
                .body(bytes);
    }

    /**
     * 把面板上的一次操作转给云电脑。
     *
     * <p>请求体:{@code {type: "click"|"move"|"wheel"|"key"|"type", ...}}。
     * 坐标按<b>视口像素</b>(0..width / 0..height),前端负责把 <img> 上的位置换算过来。
     * 单次只处理一个事件:面板的点击频率低,批处理只会让失败定位变难。
     *
     * @return {@code {status:"ok", type:"click"}}
     */
    @PostMapping("/input")
    public Map<String, Object> input(@RequestBody Map<String, Object> body)
    {
        JSONObject args = new JSONObject(body);
        // 桌面档走 X11(xdotool):原生弹窗/菜单不在 CDP 管辖内,只有 xdotool 能碰到
        if ("desktop".equalsIgnoreCase(args.getString("source"))
                && props.getDesktop().isEnabled())
        {
            return desktopTools.input(args);
        }
        // 窗口档同理,只是坐标以浏览器窗口左上角为原点,由 DesktopTools 加上窗口偏移
        if ("window".equalsIgnoreCase(args.getString("source"))
                && props.getDesktop().isEnabled())
        {
            return desktopTools.inputWindow(args);
        }
        return browserSession.input(args);
    }

    /**
     * 浏览器窗口在屏幕上的位置与大小(面板「窗口」档用)。
     *
     * <p>返回 {@code enabled=false} 表示节点上找不到 Chromium 窗口(xdotool 查不到,
     * 或这根本不是 X11 桌面)—— 面板据此把这一档置灰,而不是给一张空图。
     */
    private Map<String, Object> describeWindow()
    {
        Map<String, Object> window = new LinkedHashMap<>();
        if (!props.getDesktop().isEnabled())
        {
            window.put("enabled", false);
            return window;
        }
        int[] rect = desktopTools.windowRect();
        if (rect == null)
        {
            window.put("enabled", false);
            return window;
        }
        window.put("enabled", true);
        window.put("x", rect[0]);
        window.put("y", rect[1]);
        window.put("width", rect[2]);
        window.put("height", rect[3]);
        return window;
    }

    private Map<String, Object> describeBrowser()
    {
        Map<String, Object> browser = new LinkedHashMap<>();
        try
        {
            JSONObject info = browserSession.pageInfo();
            browser.put("online", true);
            browser.put("url", info.getString("url"));
            browser.put("title", info.getString("title"));
            browser.put("ready", info.getString("ready"));
            browser.put("targetId", browserSession.getCdp().getTargetId());
            browser.put("width", props.getBrowser().getViewportWidth());
            browser.put("height", props.getBrowser().getViewportHeight());
        }
        catch (RuntimeException e)
        {
            browser.put("online", false);
            browser.put("error", e.getMessage());
        }
        return browser;
    }

    /** 流的摘要:排查「面板为什么没走实时流 / 流有没有被关掉」时用 */
    private Map<String, Object> describeStream()
    {
        Map<String, Object> stream = new LinkedHashMap<>();
        stream.put("enabled", props.getLive().isStreamEnabled());
        stream.putAll(screencast.describe());
        return stream;
    }

    private Map<String, Object> describeDesktop()
    {
        Map<String, Object> desktop = new LinkedHashMap<>();
        desktop.put("enabled", props.getDesktop().isEnabled());
        desktop.put("display", props.getDesktop().getDisplay());
        if (props.getDesktop().isEnabled())
        {
            int[] size = desktopTools.displaySize();
            if (size != null)
            {
                desktop.put("width", size[0]);
                desktop.put("height", size[1]);
            }
        }
        return desktop;
    }
}
