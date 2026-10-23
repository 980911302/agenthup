package com.ruoyi.cloudbox.browser;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.cloudbox.CloudboxProperties;
import com.ruoyi.cloudbox.WorkspaceOutputs;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.system.tool.AiToolProperties;

/**
 * 浏览器会话:CDP 之上的「人类可读动作」层。
 *
 * <p><b>点的是真鼠标,不是 el.click()</b>:先 JS 算元素中心(顺带 scrollIntoView),
 * 再派发 {@code Input.dispatchMouseEvent}。这样拿到的事件 {@code isTrusted=true},
 * 能穿过大多数「检测脚本点击」的前端框架;而 {@code el.click()} 在 React 受控组件、
 * 有遮罩层的弹窗上经常无声失败。
 *
 * <p><b>视口固定</b>:每次重连后重设 {@code Emulation.setDeviceMetricsOverride}。
 * 不设的话视口跟着窗口大小走,同一段脚本在 headless 与 headed 下算出的坐标不同,
 * 点击位置会漂。
 *
 * <p><b>超时分层</b>:导航等 {@code Page.loadEventFired} 用较长的
 * {@code navigate-timeout-ms}(默认 25s,必须小于主应用 MCP client 的 60s);
 * 其余单次动作 {@code action-timeout-ms}(默认 15s)。导航事件没来不直接判失败 ——
 * 长轮询页面、被广告卡住的页面常常 load 事件迟到,但 DOM 已经可用。
 */
public final class BrowserSession
{
    private static final Logger log = LoggerFactory.getLogger(BrowserSession.class);

    /**
     * 单次输入派发超过这个耗时,就当成「页面被判为不可见」(见 {@link #wake()})。
     *
     * <p>正常派发是个位数毫秒、最小化后是 5 秒,中间空得很,取 800ms 不会误判。
     */
    private static final long SLOW_INPUT_WAKE_MS = 800;

    private final CdpClient cdp;
    private final CloudboxProperties props;
    private final AiToolProperties aiToolProperties;

    /**
     * 视口已在哪条连接上设过(见 {@link CdpClient#getConnectionGeneration()})。
     *
     * <p>按连接而不是按 target 判断:Page.enable 与视口覆盖都挂在 DevTools 会话上,
     * 连接一断就失效 —— 哪怕重连回的是同一个 target。按 target 比的话,别处(状态接口的
     * pageInfo)先把连接悄悄连回来,这里就会误以为「没换页、不用重设」,视口退回窗口大小,
     * 点击坐标与实时流的画面尺寸一起漂。
     */
    private volatile long readyGeneration = -1;

    public BrowserSession(CdpClient cdp, CloudboxProperties props, AiToolProperties aiToolProperties)
    {
        this.cdp = cdp;
        this.props = props;
        this.aiToolProperties = aiToolProperties;
    }

    public CdpClient getCdp()
    {
        return cdp;
    }

    // ------------------------------------------------------------------ 远程输入

    /**
     * 把「人在面板上的操作」转成 CDP 输入事件。
     *
     * <p>坐标一律按<b>视口像素</b>解释(0..viewportWidth / 0..viewportHeight),
     * 前端负责把它在 <img> 上的点击位置换算过来 —— 云节点不知道面板被缩放到多大。
     *
     * <p>这里是「人接管」的入口:与 agent 走的是同一套 {@link #mouseClick} /
     * {@link #pressKey},所以人看到的反馈和模型调用完全一致(受控组件照样认
     * {@code Input.insertText})。
     */
    public JSONObject input(JSONObject args)
    {
        String type = args.getString("type");
        if (type == null || type.isBlank())
        {
            throw new ServiceException("缺少 type(click / move / wheel / key / type)");
        }
        ensureReady();
        long startedAt = System.nanoTime();
        JSONObject out = new JSONObject();
        switch (type)
        {
            case "click" ->
            {
                int x = requireCoord(args, "x");
                int y = requireCoord(args, "y");
                String button = args.getString("button");
                mouseClick(x, y, button);
                if (args.getIntValue("clickCount", 1) > 1)
                {
                    // 双击:CDP 要求 clickCount=2 才有 dblclick 语义
                    mouseClick(x, y, button);
                }
            }
            case "dblclick" ->
            {
                int x = requireCoord(args, "x");
                int y = requireCoord(args, "y");
                String button = args.getString("button");
                mouseClick(x, y, button);
                dispatchMouse("mousePressed", x, y, button, buttonsOf(button), 2);
                dispatchMouse("mouseReleased", x, y, button, 0, 2);
            }
            case "mousedown" ->
            {
                int x = requireCoord(args, "x");
                int y = requireCoord(args, "y");
                String button = args.getString("button");
                dispatchMouse("mousePressed", x, y, button, buttonsOf(button),
                        args.getIntValue("clickCount", 1));
            }
            case "mousemove" ->
            {
                int x = requireCoord(args, "x");
                int y = requireCoord(args, "y");
                // 拖动时必须带 buttons 位掩码,否则页面认为"没按着",选不中文字、拖不动元素
                dispatchMouse("mouseMoved", x, y, args.getString("button"),
                        args.getIntValue("buttons", 0), 0);
            }
            case "mouseup" ->
            {
                int x = requireCoord(args, "x");
                int y = requireCoord(args, "y");
                String button = args.getString("button");
                dispatchMouse("mouseReleased", x, y, button, 0,
                        args.getIntValue("clickCount", 1));
            }
            case "move" ->
            {
                int x = requireCoord(args, "x");
                int y = requireCoord(args, "y");
                JSONObject move = new JSONObject();
                move.put("type", "mouseMoved");
                move.put("x", x);
                move.put("y", y);
                move.put("button", "none");
                cdp.send("Input.dispatchMouseEvent", move, props.getBrowser().getActionTimeoutMs());
            }
            case "wheel" ->
            {
                int x = args.getIntValue("x", props.getBrowser().getViewportWidth() / 2);
                int y = args.getIntValue("y", props.getBrowser().getViewportHeight() / 2);
                JSONObject wheel = new JSONObject();
                wheel.put("type", "mouseWheel");
                wheel.put("x", x);
                wheel.put("y", y);
                wheel.put("deltaX", args.getIntValue("deltaX", 0));
                wheel.put("deltaY", args.getIntValue("deltaY", 0));
                cdp.send("Input.dispatchMouseEvent", wheel, props.getBrowser().getActionTimeoutMs());
            }
            case "key" ->
            {
                String key = args.getString("key");
                if (key == null || key.isBlank())
                {
                    throw new ServiceException("key 不能为空");
                }
                pressKey(key);
            }
            case "type" ->
            {
                String text = args.getString("text");
                if (text == null || text.isEmpty())
                {
                    return new JSONObject();
                }
                JSONObject params = new JSONObject();
                params.put("text", text);
                cdp.send("Input.insertText", params, props.getBrowser().getActionTimeoutMs());
            }
            // 以下几种给面板的右键菜单用:原生菜单拍不到,面板自己画一个
            case "contextmenu" ->
            {
                int x = requireCoord(args, "x");
                int y = requireCoord(args, "y");
                out.put("pageMenu", contextMenu(x, y));
            }
            case "back" -> history(-1);
            case "forward" -> history(1);
            case "reload" -> cdp.send("Page.reload", new JSONObject(), props.getBrowser().getActionTimeoutMs());
            case "copy" -> out.put("text", selectedText());
            // 面板悬停时问一句「这个点上是什么光标」:截屏里没有鼠标指针(CDP 的
            // screencast 不带光标),链接变手型、正文变竖线只能靠这个字段告诉人。
            case "cursor" -> out.put("cursor",
                    cursorAt(requireCoord(args, "x"), requireCoord(args, "y")));
            default -> throw new ServiceException("不支持的输入类型: " + type);
        }
        // 自愈:这一次派发慢得反常(窗口刚被最小化/页面被判为隐藏),就地激活一次。
        // 只在上面的分支没抛异常时才走到这里,所以失败路径不会多付三次 CDP 往返。
        if ((System.nanoTime() - startedAt) / 1_000_000 > SLOW_INPUT_WAKE_MS)
        {
            log.info("输入派发耗时 {}ms,疑似页面被判为不可见,重新激活",
                    (System.nanoTime() - startedAt) / 1_000_000);
            wake();
        }
        out.put("status", "ok");
        out.put("type", type);
        return out;
    }

    /**
     * 面板上的右键:交给页面,但不让 Chromium 弹原生菜单。
     *
     * <p>原生右键菜单是 Chromium 自己画的独立窗口:页面截图拍不到(面板上看着「右键没反应」),
     * CDP 模拟的输入也关不掉它 —— 会一直挂在云电脑屏幕上,桌面档里看得见,还挡操作。
     * 所以先在 window 上挂一个一次性监听(冒泡阶段、此刻最后注册,排在页面所有处理之后):
     * 页面自己处理了右键(自定义菜单画在 DOM 里,截图看得见)就不管;没处理就 preventDefault
     * 拦下原生菜单,由面板画自己的菜单。
     *
     * <p>已知漏网:右键落在 iframe 里,或页面在 document 上 stopPropagation —— 监听收不到,
     * 原生菜单照弹(只是拍不到);此时返回 false,面板照样出自己的菜单。
     *
     * @return 页面是否自己处理了右键(true 时面板不再叠一层菜单)
     */
    private boolean contextMenu(int x, int y)
    {
        long timeout = props.getBrowser().getActionTimeoutMs();
        cdp.evaluate("(() => { window.__cloudboxContextMenu = null;"
                + " window.addEventListener('contextmenu', e => {"
                + "   window.__cloudboxContextMenu = e.defaultPrevented;"
                + "   if (!e.defaultPrevented) e.preventDefault();"
                + " }, { once: true }); })()", timeout);
        // dispatchMouseEvent 要等渲染进程处理完才返回,contextmenu 此时已经派发过了
        mouseClick(x, y, "right");
        return Boolean.TRUE.equals(cdp.evaluate("window.__cloudboxContextMenu === true", timeout));
    }

    /**
     * 后退/前进:走导航历史,而不是发 Alt+← —— CDP 模拟的按键只到渲染进程,
     * 到不了浏览器自己的快捷键。
     */
    private void history(int delta)
    {
        long timeout = props.getBrowser().getActionTimeoutMs();
        JSONObject history = cdp.send("Page.getNavigationHistory", new JSONObject(), timeout);
        JSONArray entries = history.getJSONArray("entries");
        int target = history.getIntValue("currentIndex") + delta;
        if (entries == null || target < 0 || target >= entries.size())
        {
            throw new ServiceException(delta < 0 ? "没有可后退的页面" : "没有可前进的页面");
        }
        JSONObject params = new JSONObject();
        params.put("entryId", entries.getJSONObject(target).getIntValue("id"));
        cdp.send("Page.navigateToHistoryEntry", params, timeout);
    }

    /**
     * 当前选中的文字,给面板「复制到本机剪贴板」用(云电脑自己的剪贴板人够不着)。
     * 输入框里的选区 getSelection() 拿不到,要单独取;密码框不给。
     */
    private String selectedText()
    {
        Object text = cdp.evaluate("(() => {"
                + " const a = document.activeElement;"
                + " if (a && typeof a.selectionStart === 'number' && a.selectionStart !== a.selectionEnd"
                + "     && a.type !== 'password')"
                + "   return a.value.substring(a.selectionStart, a.selectionEnd);"
                + " return String(window.getSelection() || '');"
                + "})()", props.getBrowser().getActionTimeoutMs());
        return text == null ? "" : text.toString();
    }

    private static int requireCoord(JSONObject args, String field)
    {
        Integer value = args.getInteger(field);
        if (value == null)
        {
            throw new ServiceException("缺少坐标 " + field);
        }
        return value;
    }

    // ------------------------------------------------------------------ 导航

    public JSONObject navigate(String rawUrl, Long timeoutOverrideMs)
    {
        if (rawUrl == null || rawUrl.isBlank())
        {
            throw new ServiceException("vmNavigate 缺少 url");
        }
        String url = normalizeUrl(rawUrl.trim());
        long timeout = timeoutOverrideMs == null || timeoutOverrideMs <= 0
                ? props.getBrowser().getNavigateTimeoutMs()
                : Math.min(timeoutOverrideMs, props.getBrowser().getNavigateTimeoutMs());

        ensureReady();
        // 先登记事件再触发:快页面会在 navigate 返回前就发完 loadEventFired
        java.util.concurrent.CompletableFuture<JSONObject> loaded =
                cdp.awaitEvent("Page.loadEventFired", timeout);

        JSONObject params = new JSONObject();
        params.put("url", url);
        JSONObject result = cdp.send("Page.navigate", params, timeout);
        String errorText = result.getString("errorText");
        if (errorText != null)
        {
            throw new ServiceException("导航失败: " + errorText);
        }

        boolean loadFired = true;
        try
        {
            loaded.get(timeout, java.util.concurrent.TimeUnit.MILLISECONDS);
        }
        catch (java.util.concurrent.TimeoutException e)
        {
            loadFired = false;
            log.info("导航 {} 未在 {}ms 内收到 loadEventFired,DOM 可能已可用", url, timeout);
        }
        catch (Exception e)
        {
            loadFired = false;
        }

        JSONObject info = pageInfo();
        info.put("status", "ok");
        info.put("loaded", loadFired);
        if (!loadFired)
        {
            info.put("hint", "load 事件未在超时内到达,页面可能仍在加载;可再用 vmWaitFor 等具体元素");
        }
        return info;
    }

    private static String normalizeUrl(String url)
    {
        if (url.startsWith("http://") || url.startsWith("https://")
                || url.startsWith("file://") || url.startsWith("about:"))
        {
            return url;
        }
        return "https://" + url;
    }

    public JSONObject pageInfo()
    {
        Object raw = cdp.evaluate(
                "JSON.stringify({url:location.href,title:document.title,ready:document.readyState})",
                props.getBrowser().getActionTimeoutMs());
        return raw == null ? new JSONObject() : JSON.parseObject(raw.toString());
    }

    // ------------------------------------------------------------------ 点击

    public JSONObject click(JSONObject args)
    {
        ensureReady();
        String selector = trimToNull(args.getString("selector"));
        String button = args.getString("button");
        if (selector != null)
        {
            int index = args.getIntValue("index", 0);
            JSONObject point = hitPoint(selector, index);
            mouseClick(point.getIntValue("x"), point.getIntValue("y"), button);
            JSONObject out = new JSONObject();
            out.put("status", "ok");
            out.put("selector", selector);
            out.put("index", index);
            out.put("matches", point.getIntValue("count"));
            out.put("tag", point.getString("tag"));
            out.put("x", point.getIntValue("x"));
            out.put("y", point.getIntValue("y"));
            String text = point.getString("text");
            if (text != null && !text.isBlank())
            {
                out.put("text", text);
            }
            return out;
        }
        Integer x = args.getInteger("x");
        Integer y = args.getInteger("y");
        if (x == null || y == null)
        {
            throw new ServiceException("vmClick 需要 selector,或同时给 x 与 y");
        }
        mouseClick(x, y, button);
        JSONObject out = new JSONObject();
        out.put("status", "ok");
        out.put("x", x);
        out.put("y", y);
        return out;
    }

    private JSONObject hitPoint(String selector, int index)
    {
        String js = "(() => {"
                + " const els = document.querySelectorAll(" + quote(selector) + ");"
                + " const el = els[" + Math.max(0, index) + "];"
                + " if (!el) return null;"
                + " el.scrollIntoView({block:'center', inline:'center'});"
                + " const r = el.getBoundingClientRect();"
                + " return {x: Math.round(r.left + r.width / 2), y: Math.round(r.top + r.height / 2),"
                + "   count: els.length, tag: el.tagName.toLowerCase(),"
                + "   text: (el.innerText || el.textContent || '').trim().slice(0, 80)};"
                + "})()";
        Object raw = cdp.evaluate(js, props.getBrowser().getActionTimeoutMs());
        if (raw == null)
        {
            throw new ServiceException("找不到元素: " + selector
                    + (index > 0 ? "(index=" + index + ")" : ""));
        }
        if (raw instanceof JSONObject object)
        {
            return object;
        }
        return JSON.parseObject(raw.toString());
    }

    private void mouseClick(int x, int y, String button)
    {
        String btn = button == null || button.isBlank() ? "left" : button.toLowerCase(Locale.ROOT);
        JSONObject move = new JSONObject();
        move.put("type", "mouseMoved");
        move.put("x", x);
        move.put("y", y);
        move.put("button", "none");
        cdp.send("Input.dispatchMouseEvent", move, props.getBrowser().getActionTimeoutMs());

        dispatchMouse("mousePressed", x, y, btn, buttonsOf(btn), 1);
        dispatchMouse("mouseReleased", x, y, btn, 0, 1);
    }

    /**
     * 单个鼠标事件。
     *
     * <p>{@code buttons} 是<b>按下中的键位掩码</b>(左 1 / 右 2 / 中 4),
     * 与 {@code button}(这一次事件的键)不同 —— 拖动过程中鼠标键一直按着,
     * 必须靠 buttons 告诉页面"还按着",否则选择、拖放都不成立。
     */
    private void dispatchMouse(String type, int x, int y, String button, int buttons, int clickCount)
    {
        String btn = button == null || button.isBlank() ? "left" : button.toLowerCase(Locale.ROOT);
        JSONObject event = new JSONObject();
        event.put("type", type);
        event.put("x", x);
        event.put("y", y);
        event.put("button", "mouseMoved".equals(type) && buttons == 0 ? "none" : btn);
        event.put("buttons", buttons);
        if (clickCount > 0)
        {
            event.put("clickCount", clickCount);
        }
        cdp.send("Input.dispatchMouseEvent", event, props.getBrowser().getActionTimeoutMs());
    }

    /**
     * 视口某点上的光标形状(元素计算样式里的 {@code cursor})。
     *
     * <p>只回关键字那一档:页面可以写 {@code cursor: url(远端地址)},照搬等于替它发一条
     * 外链请求,面板侧也会再过滤一次。点上没有元素(视口外)按 default。
     */
    private String cursorAt(int x, int y)
    {
        String js = "(() => { const el = document.elementFromPoint(" + x + ", " + y + ");"
                + " if (!el) return 'default';"
                + " return getComputedStyle(el).cursor || 'default'; })()";
        Object raw = cdp.evaluate(js, props.getBrowser().getActionTimeoutMs());
        return raw == null ? "default" : String.valueOf(raw);
    }

    private static int buttonsOf(String button)
    {
        String btn = button == null ? "left" : button.toLowerCase(Locale.ROOT);
        return switch (btn)
        {
            case "right" -> 2;
            case "middle" -> 4;
            default -> 1;
        };
    }

    // ------------------------------------------------------------------ 填表

    public JSONObject fill(JSONObject args)
    {
        String selector = trimToNull(args.getString("selector"));
        if (selector == null)
        {
            throw new ServiceException("vmFill 缺少 selector");
        }
        String text = args.getString("text");
        if (text == null)
        {
            text = "";
        }
        ensureReady();

        // 顺带回传输入框中心(focus 会把它滚进视口,所以要在 focus 之后量):
        // 「云电脑」面板据此把 agent 的光标移到输入框上,而不是只在角落里弹个「正在输入」
        String js = "(() => {"
                + " const el = document.querySelector(" + quote(selector) + ");"
                + " if (!el) return null;"
                + " el.focus();"
                + " if ('value' in el) {"
                + "   el.value = '';"
                + "   el.dispatchEvent(new Event('input', {bubbles:true}));"
                + " } else if (el.isContentEditable) {"
                + "   el.textContent = '';"
                + " }"
                + " const r = el.getBoundingClientRect();"
                + " return {x: Math.round(r.left + r.width / 2), y: Math.round(r.top + r.height / 2)};"
                + "})()";
        Object focused = cdp.evaluate(js, props.getBrowser().getActionTimeoutMs());
        if (focused == null)
        {
            throw new ServiceException("找不到输入框: " + selector);
        }
        JSONObject point = focused instanceof JSONObject object
                ? object
                : JSON.parseObject(focused.toString());
        if (!text.isEmpty())
        {
            // insertText 会走真实的输入法通道,触发 input/change,React 受控组件才认
            JSONObject params = new JSONObject();
            params.put("text", text);
            cdp.send("Input.insertText", params, props.getBrowser().getActionTimeoutMs());
        }
        boolean submitted = false;
        if (Boolean.TRUE.equals(args.getBoolean("submit")))
        {
            pressKey("Enter");
            submitted = true;
        }
        JSONObject out = new JSONObject();
        out.put("status", "ok");
        out.put("selector", selector);
        out.put("chars", text.length());
        out.put("submitted", submitted);
        out.put("x", point.getInteger("x"));
        out.put("y", point.getInteger("y"));
        return out;
    }

    // ------------------------------------------------------------------ 读页面

    public JSONObject readPage(JSONObject args)
    {
        String selector = trimToNull(args.getString("selector"));
        String mode = args.getString("mode");
        boolean html = "html".equalsIgnoreCase(mode);
        int maxChars = args.getIntValue("maxChars", props.getBrowser().getReadMaxChars());
        if (maxChars < 200)
        {
            maxChars = 200;
        }
        ensureReady();

        String target = selector == null ? "document.body" : "document.querySelector(" + quote(selector) + ")";
        String js = html
                ? "(() => { const el = " + target + "; return el ? el.outerHTML : null; })()"
                : "(() => { const el = " + target + "; return el ? (el.innerText || el.textContent || '') : null; })()";
        Object raw = cdp.evaluate(js, props.getBrowser().getActionTimeoutMs());
        if (raw == null)
        {
            throw new ServiceException("找不到元素: " + selector);
        }
        String content = raw.toString();
        JSONObject info = pageInfo();
        JSONObject out = new JSONObject();
        out.put("status", "ok");
        out.put("url", info.getString("url"));
        out.put("title", info.getString("title"));
        out.put("length", content.length());
        out.put("truncated", content.length() > maxChars);
        out.put("content", truncateKeepingEnds(content, maxChars));
        return out;
    }

    /**
     * 超长文本截断:保留头尾、砍中间。
     *
     * <p>与仓库里 {@code ToolResultText} 的取舍一致 —— 头是结论,尾往往是
     * 「下一页/继续」一类可操作的线索,只留头会让模型永远够不到后半段。
     */
    static String truncateKeepingEnds(String text, int maxChars)
    {
        if (text == null || text.length() <= maxChars)
        {
            return text;
        }
        int tailChars = Math.min(2000, Math.max(200, maxChars / 5));
        int headChars = Math.max(1, maxChars - tailChars);
        int dropped = text.length() - headChars - tailChars;
        return text.substring(0, headChars)
                + "\n…[已截断 " + dropped + " 字符]…\n"
                + text.substring(text.length() - tailChars);
    }

    // ------------------------------------------------------------------ 截图

    public JSONObject screenshot(JSONObject args)
    {
        ensureReady();
        boolean fullPage = Boolean.TRUE.equals(args.getBoolean("fullPage"));
        String format = args.getString("format");
        format = format == null || format.isBlank() ? "png" : format.toLowerCase(Locale.ROOT);
        if (!"png".equals(format) && !"jpeg".equals(format))
        {
            throw new ServiceException("format 只支持 png 或 jpeg");
        }

        byte[] bytes = capture(format, fullPage, args.getIntValue("quality", 80));

        String fileName = "vm-shot-" + UUID.randomUUID() + "." + format;
        Path target = workspaceOutputs().resolve(fileName);
        try
        {
            Files.write(target, bytes);
        }
        catch (IOException e)
        {
            throw new ServiceException("截图写入工作区失败: " + e.getMessage());
        }

        JSONObject info = pageInfo();
        JSONObject out = new JSONObject();
        out.put("status", "ok");
        out.put("path", "outputs/" + fileName);
        out.put("bytes", bytes.length);
        out.put("url", info.getString("url"));
        out.put("title", info.getString("title"));
        out.put("message", "截图已生成 outputs/" + fileName
                + "。前端工作区抽屉可直接查看;模型侧拿不到像素,需要视觉判断请把该文件作为附件。");
        return out;
    }

    /**
     * 只取像素、不落盘 —— 给「云电脑」实时画面面板用。
     *
     * <p>与 {@link #screenshot} 分开:实时画面每 2 秒刷一次,若也写工作区,
     * outputs/ 会被几十份副本淹掉,用户根本找不到自己要的那张。
     *
     * @param format png 或 jpeg
     * @param fullPage 是否整页(实时画面恒为 false)
     * @param quality jpeg 质量,png 忽略
     */
    public byte[] capture(String format, boolean fullPage, int quality)
    {
        ensureReady();
        JSONObject params = new JSONObject();
        params.put("format", format);
        if ("jpeg".equals(format))
        {
            params.put("quality", Math.max(1, Math.min(100, quality)));
        }
        if (fullPage)
        {
            JSONObject metrics = cdp.send("Page.getLayoutMetrics", new JSONObject(),
                    props.getBrowser().getActionTimeoutMs());
            JSONObject size = metrics.getJSONObject("cssContentSize");
            if (size == null)
            {
                size = metrics.getJSONObject("contentSize");
            }
            if (size != null)
            {
                JSONObject clip = new JSONObject();
                clip.put("x", 0);
                clip.put("y", 0);
                clip.put("width", size.getDoubleValue("width"));
                clip.put("height", size.getDoubleValue("height"));
                clip.put("scale", 1);
                params.put("clip", clip);
                params.put("captureBeyondViewport", true);
            }
        }

        JSONObject result = cdp.send("Page.captureScreenshot", params,
                props.getBrowser().getNavigateTimeoutMs());
        String data = result.getString("data");
        if (data == null || data.isBlank())
        {
            throw new ServiceException("截图失败: Chromium 未返回图像数据");
        }
        return Base64.getDecoder().decode(data);
    }

    private Path workspaceOutputs()
    {
        return WorkspaceOutputs.directory(aiToolProperties);
    }

    // ------------------------------------------------------------------ 滚动

    public JSONObject scroll(JSONObject args)
    {
        ensureReady();
        int dy = args.getIntValue("dy", 600);
        int dx = args.getIntValue("dx", 0);
        if (dy == 0 && dx == 0)
        {
            throw new ServiceException("vmScroll 的 dy 与 dx 不能同时为 0");
        }
        JSONObject params = new JSONObject();
        params.put("type", "mouseWheel");
        params.put("x", props.getBrowser().getViewportWidth() / 2);
        params.put("y", props.getBrowser().getViewportHeight() / 2);
        params.put("deltaX", dx);
        params.put("deltaY", dy);
        cdp.send("Input.dispatchMouseEvent", params, props.getBrowser().getActionTimeoutMs());

        Object position = cdp.evaluate(
                "JSON.stringify({x: Math.round(window.scrollX), y: Math.round(window.scrollY)})",
                props.getBrowser().getActionTimeoutMs());
        JSONObject out = position == null
                ? new JSONObject()
                : JSON.parseObject(position.toString());
        out.put("status", "ok");
        out.put("scrolledBy", dy);
        return out;
    }

    // ------------------------------------------------------------------ 按键

    public JSONObject key(JSONObject args)
    {
        String spec = trimToNull(args.getString("key"));
        if (spec == null)
        {
            throw new ServiceException("vmKey 缺少 key,如 \"Enter\" 或 \"Control+a\"");
        }
        ensureReady();
        pressKey(spec);
        JSONObject out = new JSONObject();
        out.put("status", "ok");
        out.put("key", spec);
        return out;
    }

    void pressKey(String spec)
    {
        KeyStroke stroke = KeyStroke.parse(spec);
        JSONObject down = new JSONObject();
        down.put("type", stroke.text != null ? "keyDown" : "rawKeyDown");
        down.put("key", stroke.key);
        if (stroke.code != null)
        {
            down.put("code", stroke.code);
        }
        down.put("windowsVirtualKeyCode", stroke.virtualKey);
        down.put("nativeVirtualKeyCode", stroke.virtualKey);
        down.put("modifiers", stroke.modifiers);
        if (stroke.text != null)
        {
            down.put("text", stroke.text);
        }
        cdp.send("Input.dispatchKeyEvent", down, props.getBrowser().getActionTimeoutMs());

        JSONObject up = new JSONObject();
        up.put("type", "keyUp");
        up.put("key", stroke.key);
        if (stroke.code != null)
        {
            up.put("code", stroke.code);
        }
        up.put("windowsVirtualKeyCode", stroke.virtualKey);
        up.put("nativeVirtualKeyCode", stroke.virtualKey);
        up.put("modifiers", stroke.modifiers);
        cdp.send("Input.dispatchKeyEvent", up, props.getBrowser().getActionTimeoutMs());
    }

    // ------------------------------------------------------------------ 等待

    public JSONObject waitFor(JSONObject args)
    {
        String selector = trimToNull(args.getString("selector"));
        if (selector == null)
        {
            throw new ServiceException("vmWaitFor 缺少 selector");
        }
        String state = args.getString("state");
        state = state == null || state.isBlank() ? "visible" : state.toLowerCase(Locale.ROOT);
        long timeout = args.getLongValue("timeoutMs", 10_000L);
        if (timeout <= 0)
        {
            timeout = 10_000L;
        }
        ensureReady();

        String js = switch (state)
        {
            case "gone", "hidden" -> "(() => document.querySelector(" + quote(selector) + ") === null)()";
            case "present", "attached" -> "(() => document.querySelector(" + quote(selector) + ") !== null)()";
            default -> "(() => {"
                    + " const el = document.querySelector(" + quote(selector) + ");"
                    + " if (!el) return false;"
                    + " const r = el.getBoundingClientRect();"
                    + " const s = getComputedStyle(el);"
                    + " return r.width > 0 && r.height > 0"
                    + "   && s.visibility !== 'hidden' && s.display !== 'none';"
                    + "})()";
        };

        long started = System.currentTimeMillis();
        long deadline = started + timeout;
        while (System.currentTimeMillis() < deadline)
        {
            try
            {
                if (Boolean.TRUE.equals(cdp.evaluate(js, props.getBrowser().getActionTimeoutMs())))
                {
                    JSONObject out = new JSONObject();
                    out.put("status", "ok");
                    out.put("selector", selector);
                    out.put("state", state);
                    out.put("waitedMs", System.currentTimeMillis() - started);
                    return out;
                }
            }
            catch (ServiceException e)
            {
                // 页面正在跳转时 evaluate 可能短暂失败,继续等即可
                log.debug("waitFor 轮询暂不可用: {}", e.getMessage());
            }
            try
            {
                Thread.sleep(200L);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
                break;
            }
        }
        throw new ServiceException("等待超时(" + timeout + "ms): " + selector + " 未达到 " + state + " 状态");
    }

    // ------------------------------------------------------------------ 公共

    /**
     * 触发连接(必要时选页/建连),并在换了连接后重设视口。
     *
     * <p>公开给实时流({@code BrowserScreencast})开播前调用:screencast 的画面尺寸取自视口,
     * 视口没设好就开播,出来的是窗口大小的画面。
     */
    public synchronized void ensureReady()
    {
        // 只在「没连接」或「换了连接」时才发 Page.enable:
        // 每次输入都发一遍纯属浪费,还平白增加并发发送的碰撞机会。
        if (!cdp.isConnected() || cdp.getConnectionGeneration() != readyGeneration)
        {
            cdp.send("Page.enable", new JSONObject(), props.getBrowser().getActionTimeoutMs());
            // 记 Page.enable 所在的连接:设视口途中若又断线重连,代号对不上,下次进来会整套重来
            long generation = cdp.getConnectionGeneration();
            applyViewport();
            wake();
            readyGeneration = generation;
        }
    }

    /**
     * 让页面处于「有人看着」的状态。
     *
     * <p><b>为什么必须做</b>:Chromium 对不可见/最小化的页面会把
     * {@code Input.dispatchMouseEvent} 的派发拖到几秒之后 —— 实测把云节点上的浏览器窗口
     * 最小化后,同样一次 {@code mousemove} 从 8ms 变成 5s(点击却不受影响,所以只坏悬停)。
     * 云节点的窗口常常没人看、被最小化,面板上的跟随于是成了「几秒一动」。
     *
     * <p>三件事各管一层:{@code bringToFront} 激活标签页、焦点仿真让页面自己认为有焦点、
     * {@code setWebLifecycleState(active)} 阻止被冻结。窗口最小化时 bringToFront 未必
     * 还原得了窗口,但页面侧这三层已经足够让派发不再等帧。失败不影响后续操作。
     */
    public void wake()
    {
        long timeout = props.getBrowser().getActionTimeoutMs();
        try
        {
            cdp.send("Page.bringToFront", new JSONObject(), timeout);
            JSONObject focus = new JSONObject();
            focus.put("enabled", true);
            cdp.send("Emulation.setFocusEmulationEnabled", focus, timeout);
            JSONObject state = new JSONObject();
            state.put("state", "active");
            cdp.send("Page.setWebLifecycleState", state, timeout);
        }
        catch (RuntimeException e)
        {
            log.debug("激活页面失败(不影响操作): {}", e.getMessage());
        }
    }

    private void applyViewport()
    {
        JSONObject params = new JSONObject();
        params.put("width", props.getBrowser().getViewportWidth());
        params.put("height", props.getBrowser().getViewportHeight());
        params.put("deviceScaleFactor", 1);
        params.put("mobile", false);
        cdp.send("Emulation.setDeviceMetricsOverride", params,
                props.getBrowser().getActionTimeoutMs());
    }

    static String quote(String value)
    {
        return JSON.toJSONString(value);
    }

    static String trimToNull(String value)
    {
        if (value == null)
        {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /**
     * 键盘事件参数。
     *
     * <p>CDP 要求 {@code key}/{@code code}/{@code windowsVirtualKeyCode} 三者配套,
     * 只给 {@code key} 的话,依赖 {@code event.code} 的前端快捷键(VSCode 类编辑器、
     * 部分富文本)收不到。修饰键用 bitmask:Alt=1、Ctrl=2、Meta=4、Shift=8。
     */
    static final class KeyStroke
    {
        private static final Map<String, Object[]> SPECIAL = new HashMap<>();

        static
        {
            // 名字 → {key, code, virtualKey, text}
            put("enter", "Enter", "Enter", 13, "\r");
            put("tab", "Tab", "Tab", 9, null);
            put("escape", "Escape", "Escape", 27, null);
            put("esc", "Escape", "Escape", 27, null);
            put("backspace", "Backspace", "Backspace", 8, null);
            put("delete", "Delete", "Delete", 46, null);
            put("arrowup", "ArrowUp", "ArrowUp", 38, null);
            put("arrowdown", "ArrowDown", "ArrowDown", 40, null);
            put("arrowleft", "ArrowLeft", "ArrowLeft", 37, null);
            put("arrowright", "ArrowRight", "ArrowRight", 39, null);
            put("home", "Home", "Home", 36, null);
            put("end", "End", "End", 35, null);
            put("pageup", "PageUp", "PageUp", 33, null);
            put("pagedown", "PageDown", "PageDown", 34, null);
            put("space", " ", "Space", 32, " ");
        }

        private static void put(String name, String key, String code, int virtualKey, String text)
        {
            SPECIAL.put(name, new Object[] { key, code, virtualKey, text });
        }

        final String key;
        final String code;
        final int virtualKey;
        final String text;
        final int modifiers;

        private KeyStroke(String key, String code, int virtualKey, String text, int modifiers)
        {
            this.key = key;
            this.code = code;
            this.virtualKey = virtualKey;
            this.text = text;
            this.modifiers = modifiers;
        }

        static KeyStroke parse(String spec)
        {
            String[] parts = spec.split("\\+");
            int modifiers = 0;
            int last = parts.length - 1;
            for (int i = 0; i < last; i++)
            {
                String modifier = parts[i].trim().toLowerCase(Locale.ROOT);
                modifiers |= switch (modifier)
                {
                    case "alt", "option" -> 1;
                    case "ctrl", "control" -> 2;
                    case "meta", "cmd", "command", "win", "super" -> 4;
                    case "shift" -> 8;
                    default -> 0;
                };
            }
            String base = parts[last].trim();
            if (base.isEmpty())
            {
                throw new ServiceException("按键不合法: " + spec);
            }
            Object[] special = SPECIAL.get(base.toLowerCase(Locale.ROOT));
            if (special != null)
            {
                String text = (String) special[3];
                // 带 Ctrl/Meta 的组合键不产生字符,否则会额外插入一个控制字符
                if ((modifiers & (2 | 4)) != 0)
                {
                    text = null;
                }
                return new KeyStroke((String) special[0], (String) special[1],
                        (Integer) special[2], text, modifiers);
            }
            if (base.length() == 1)
            {
                char c = base.charAt(0);
                boolean suppressText = (modifiers & (2 | 4)) != 0;
                String key = suppressText ? base.toLowerCase(Locale.ROOT) : base;
                String text = suppressText ? null : base;
                String code;
                int virtualKey;
                if (Character.isLetter(c))
                {
                    code = "Key" + Character.toUpperCase(c);
                    virtualKey = Character.toUpperCase(c);
                }
                else if (Character.isDigit(c))
                {
                    code = "Digit" + c;
                    virtualKey = c;
                }
                else
                {
                    code = null;
                    virtualKey = c;
                }
                return new KeyStroke(key, code, virtualKey, text, modifiers);
            }
            throw new ServiceException("不认识的按键: " + spec
                    + "(支持 Enter/Tab/Escape/Backspace/Delete/方向键/Home/End/PageUp/PageDown/Space,"
                    + "单字符,以及 Control+a 这类组合)");
        }
    }
}
