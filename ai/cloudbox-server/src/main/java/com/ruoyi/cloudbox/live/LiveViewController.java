package com.ruoyi.cloudbox.live;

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

/**
 * 「云电脑」实时画面 + 远程输入:给 desktop 右侧面板用的 HTTP 端点。
 *
 * <p><b>为什么单独开 HTTP,而不是走 MCP</b>:MCP 是给模型用的工具通道(一次调用一个结果),
 * 而面板要的是「每 2 秒一张图 + 人手点一下就有反馈」的连续交互。两者语义不同,
 * 硬塞进 MCP 只会让模型看到一堆它不需要的画面。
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

    public LiveViewController(BrowserSession browserSession, DesktopTools desktopTools,
                              CloudboxProperties props, LiveActivity activity)
    {
        this.browserSession = browserSession;
        this.desktopTools = desktopTools;
        this.props = props;
        this.activity = activity;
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
        out.put("desktop", describeDesktop());
        return out;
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
                .contentType("desktop".equalsIgnoreCase(source)
                        ? MediaType.IMAGE_PNG : MediaType.IMAGE_JPEG)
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
        return browserSession.input(args);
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
