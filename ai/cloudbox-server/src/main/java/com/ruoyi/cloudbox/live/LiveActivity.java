package com.ruoyi.cloudbox.live;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;

/**
 * agent 在云电脑上的「动作流」:给面板画「光标移过去、点一下」用。
 *
 * <p><b>为什么要单独记</b>:面板隔一会儿才拿到一张截图,两张图之间 agent 点了哪儿、
 * 敲了什么键,图上看不出来 —— 人看到的只是「画面自己跳了」。把每次工具调用的落点
 * 记下来,面板就能在旧画面上先演一遍「移过去 → 按下」,再换上新画面,因果一目了然。
 *
 * <p><b>只记 agent 的动作</b>:人在面板上的点击由面板自己就地画,不必绕服务端一圈。
 * 入口放在 MCP 边界({@code McpCloudboxBootstrap.invoke}),不放 {@code BrowserSession} ——
 * 后者的 mouseClick 也被人接管通道({@code /live/input})复用,在那里记会把人的点击
 * 回显成 agent 的。
 *
 * <p><b>不记输入原文,只记字数</b>:密码框在截图上是圆点,原文却会经这个无鉴权端点
 * 明文流出去。
 *
 * <p>纯内存环形缓冲,进程重启即清空 —— 它只服务「此刻正在看的人」,不是审计流
 * (审计在主应用的工具步骤里)。
 */
public final class LiveActivity
{
    private static final Logger log = LoggerFactory.getLogger(LiveActivity.class);

    static final int CAPACITY = 64;

    /** 元素文字只用来给标签起个名字,太长没意义,还会把面板标签撑破 */
    static final int LABEL_MAX = 40;

    /** 网址单独放宽:截在域名中间,面板就解析不出该显示的 host 了 */
    static final int URL_MAX = 512;

    /**
     * 进程标识。面板据此识别「服务端重启、seq 从 0 重来」—— 否则它手里的 after 比新的
     * seq 大,会一直以为没有新动作。
     */
    private final String stream = UUID.randomUUID().toString().substring(0, 8);

    private final int viewportWidth;
    private final int viewportHeight;
    private final Deque<Map<String, Object>> recent = new ArrayDeque<>();
    private long seq;

    /**
     * @param viewportWidth 浏览器视口宽(滚动没有落点,画在视口中央)
     * @param viewportHeight 浏览器视口高
     */
    public LiveActivity(int viewportWidth, int viewportHeight)
    {
        this.viewportWidth = viewportWidth;
        this.viewportHeight = viewportHeight;
    }

    /**
     * 工具开始执行。只记「开始」比「结束」更有意义的几个:导航要等 load(最长 25s)、
     * 等元素要轮询 —— 等它们返回再画,人早就看着画面干等半天了。
     */
    public void onToolStart(String tool, Map<String, Object> args)
    {
        try
        {
            recordStart(tool, args);
        }
        catch (RuntimeException e)
        {
            // 画面上的动画是锦上添花,任何情况下都不能让它把工具调用带崩
            log.debug("记录动作失败 tool={}: {}", tool, e.getMessage());
        }
    }

    private void recordStart(String tool, Map<String, Object> args)
    {
        JSONObject in = args == null ? new JSONObject() : new JSONObject(args);
        switch (tool == null ? "" : tool)
        {
            case "vmNavigate" -> record("browser", "navigate", detail("url", in.getString("url")));
            case "vmReadPage" -> record("browser", "read", Map.of());
            case "vmWaitFor" -> record("browser", "wait", detail("label", in.getString("selector")));
            case "vmScreenshot" -> record("browser", "screenshot", Map.of());
            case "vmDesktopScreenshot" -> record("desktop", "screenshot", Map.of());
            default ->
            {
                // 其余工具等返回后再记:落点要以执行结果为准
            }
        }
    }

    /**
     * 工具成功返回。点击、输入、按键、滚动在这里记 —— 落点取返回值:selector 点击的
     * 坐标是服务端滚动到位之后才算出来的,参数里根本没有。
     *
     * <p>失败不记:没发生的动作画出来只会误导。
     */
    public void onToolDone(String tool, Map<String, Object> args, String result)
    {
        try
        {
            recordDone(tool, args, result);
        }
        catch (RuntimeException e)
        {
            log.debug("记录动作失败 tool={}: {}", tool, e.getMessage());
        }
    }

    private void recordDone(String tool, Map<String, Object> args, String result)
    {
        JSONObject in = args == null ? new JSONObject() : new JSONObject(args);
        JSONObject out = parse(result);
        switch (tool == null ? "" : tool)
        {
            case "vmClick" -> record("browser", "click", detail(
                    "x", out.getInteger("x"), "y", out.getInteger("y"),
                    "button", in.getString("button"), "label", out.getString("text")));
            case "vmFill" -> record("browser", "fill", detail(
                    "x", out.getInteger("x"), "y", out.getInteger("y"),
                    "chars", out.getInteger("chars"), "submitted", out.getBoolean("submitted")));
            case "vmScroll" -> record("browser", "scroll", detail(
                    "x", viewportWidth / 2, "y", viewportHeight / 2,
                    "dx", in.getIntValue("dx", 0), "dy", in.getIntValue("dy", 600)));
            case "vmKey" -> record("browser", "key", detail("key", in.getString("key")));
            case "vmDesktopClick" -> record("desktop", "click", detail(
                    "x", out.getInteger("x"), "y", out.getInteger("y"),
                    "button", in.getString("button")));
            case "vmDesktopType" -> record("desktop", "type", detail("chars", out.getInteger("chars")));
            case "vmDesktopKey" -> record("desktop", "key", detail("key", in.getString("key")));
            default ->
            {
                // 读页面/截图/导航在 onToolStart 记过了
            }
        }
    }

    /**
     * 面板轮询:取 {@code after} 之后的动作。
     *
     * @param after 面板手里最后一条的 seq;小于 0(首次打开)时只回最新一条 ——
     *              用来把光标摆回 agent 上次停留的位置,而不是把积压的动作重演一遍
     * @return {@code {stream, seq, now, actions}};{@code now} 让面板按服务端时钟算「多久以前」,
     *         两台机器的时钟差不进来
     */
    public synchronized Map<String, Object> since(long after)
    {
        List<Map<String, Object>> actions = new ArrayList<>();
        if (after < 0)
        {
            if (!recent.isEmpty())
            {
                actions.add(recent.peekLast());
            }
        }
        else
        {
            for (Map<String, Object> action : recent)
            {
                if ((long) action.get("seq") > after)
                {
                    actions.add(action);
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("stream", stream);
        out.put("seq", seq);
        out.put("now", System.currentTimeMillis());
        out.put("actions", actions);
        return out;
    }

    synchronized void record(String source, String type, Map<String, Object> detail)
    {
        Map<String, Object> action = new LinkedHashMap<>();
        action.put("seq", ++seq);
        action.put("at", System.currentTimeMillis());
        action.put("source", source);
        action.put("type", type);
        action.putAll(detail);
        recent.addLast(action);
        while (recent.size() > CAPACITY)
        {
            recent.removeFirst();
        }
    }

    /** 成对的 key/value,丢掉空值 —— 面板按字段有无决定画什么,null 只会让它多判一次 */
    private static Map<String, Object> detail(Object... pairs)
    {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2)
        {
            String key = (String) pairs[i];
            Object value = pairs[i + 1];
            if (value instanceof String text)
            {
                String trimmed = text.strip();
                if (trimmed.isEmpty())
                {
                    continue;
                }
                int max = "url".equals(key) ? URL_MAX : LABEL_MAX;
                value = trimmed.length() > max ? trimmed.substring(0, max) + "…" : trimmed;
            }
            if (value != null)
            {
                out.put(key, value);
            }
        }
        return out;
    }

    private static JSONObject parse(String result)
    {
        if (result == null || result.isBlank())
        {
            return new JSONObject();
        }
        try
        {
            JSONObject parsed = JSON.parseObject(result);
            return parsed == null ? new JSONObject() : parsed;
        }
        catch (RuntimeException e)
        {
            // 返回值不是 JSON(理论上不会):照样记动作,只是没有落点
            return new JSONObject();
        }
    }
}
