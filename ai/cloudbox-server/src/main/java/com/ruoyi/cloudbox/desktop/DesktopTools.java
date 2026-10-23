package com.ruoyi.cloudbox.desktop;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.ToolCallback;

import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.cloudbox.CloudboxProperties;
import com.ruoyi.cloudbox.ToolCallbackAdapter;
import com.ruoyi.cloudbox.WorkspaceOutputs;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.system.tool.AiToolProperties;

/**
 * 桌面工具集(4 个):截屏、点击、输入、按键。
 *
 * <p><b>与浏览器工具的分界</b>:能走 CDP 就别走这里。CDP 有 DOM、有选择器、有明确的
 * 成功信号;xdotool 只有坐标和按键,既不知道点中了什么,也拿不到结果。这一组是给
 * 「CDP 够不着的原生界面」用的 —— 文件管理器、安装程序、只有 canvas 的应用、
 * 需要真实鼠标轨迹的验证码。
 *
 * <p><b>为什么要控制锁</b>:云电脑的桌面可能同时被人看着(VNC / 面板 Computer 标签页)。
 * 两边同时动鼠标只会互相打断。{@code control-lock-file} 填了就在「人接管」期间拒绝
 * agent 输入,人离开(锁过期)后自动恢复 —— 与 instabox 的 proxy 同语义,但不依赖它。
 *
 * <p><b>中文输入的已知限制</b>:{@code xdotool type} 依赖当前键盘布局,遇到中文/emoji
 * 会静默丢字符。这类内容请优先用浏览器工具(vmFill 走的是 CDP 的 insertText,没有这个问题)。
 */
public final class DesktopTools
{
    private static final Logger log = LoggerFactory.getLogger(DesktopTools.class);

    private final AiToolProperties aiToolProperties;
    private final CloudboxProperties props;

    public DesktopTools(AiToolProperties aiToolProperties, CloudboxProperties props)
    {
        this.aiToolProperties = aiToolProperties;
        this.props = props;
    }

    public List<ToolCallback> tools()
    {
        List<ToolCallback> tools = new ArrayList<>();

        tools.add(ToolCallbackAdapter.of("vmDesktopScreenshot",
                "给整块桌面(不是浏览器页面)截图,存进会话工作区的 outputs/。"
                        + "用于看原生窗口、弹窗、文件管理器当前是什么状态。"
                        + "只需要网页时请用 vmScreenshot,更清晰也更快。",
                """
                {"type":"object","properties":{}}""",
                args -> screenshot().toJSONString()));

        tools.add(ToolCallbackAdapter.of("vmDesktopClick",
                "在桌面坐标 (x,y) 上点一下。坐标以屏幕左上角为原点、像素为单位,与 vmDesktopScreenshot 的图一致。"
                        + "点之前建议先截一张图确认位置 —— 盲点很容易点错窗口。",
                """
                {"type":"object","properties":{
                  "x":{"type":"integer","description":"屏幕横坐标(像素)"},
                  "y":{"type":"integer","description":"屏幕纵坐标(像素)"},
                  "button":{"type":"string","enum":["left","middle","right"],"description":"鼠标键,默认 left"}
                },"required":["x","y"]}""",
                args -> click(args).toJSONString()));

        tools.add(ToolCallbackAdapter.of("vmDesktopType",
                "往当前焦点窗口输入文本(等价于真人打字)。调用前先用 vmDesktopClick 点中目标输入框。"
                        + "只支持 ASCII;中文/emoji 会丢字符,这类内容请改用浏览器工具。",
                """
                {"type":"object","properties":{
                  "text":{"type":"string","description":"要输入的文本"}
                },"required":["text"]}""",
                args -> type(args).toJSONString()));

        tools.add(ToolCallbackAdapter.of("vmDesktopKey",
                "向当前焦点窗口发按键,如 Return、Escape、ctrl+l、alt+Tab。"
                        + "用于确认对话框、切换窗口、触发原生应用的快捷键。",
                """
                {"type":"object","properties":{
                  "key":{"type":"string","description":"xdotool 风格的按键描述,如 Return / Escape / ctrl+l / alt+Tab"}
                },"required":["key"]}""",
                args -> key(args).toJSONString()));

        return List.copyOf(tools);
    }

    // ------------------------------------------------------------------ 动作

    /**
     * 面板「桌面」档的输入:走 X11(xdotool),不是 CDP。
     *
     * <p>为什么不能复用浏览器的输入通道:桌面档看的是整块屏,点的是窗口本身 ——
     * 原生弹窗、菜单、别的应用都不在 CDP 的管辖范围里。xdotool 才是能碰到它们的手。
     *
     * <p>坐标按<b>屏幕像素</b>解释(0..width / 0..height),见 {@link #displaySize()}。
     */
    public JSONObject input(JSONObject args)
    {
        String type = args.getString("type");
        if (type == null || type.isBlank())
        {
            throw new ServiceException("缺少 type(click / move / wheel / key / type)");
        }
        assertAgentControl();
        String xdotool = requireBinary(props.getDesktop().getXdotoolBin(), "xdotool",
                "桌面输入需要 xdotool(apt install xdotool)");
        long timeout = props.getBrowser().getActionTimeoutMs();

        switch (type)
        {
            case "click" ->
            {
                Integer x = args.getInteger("x");
                Integer y = args.getInteger("y");
                if (x == null || y == null)
                {
                    throw new ServiceException("桌面点击需要 x 与 y");
                }
                String button = args.getString("button");
                String code = switch (button == null ? "left" : button.toLowerCase(Locale.ROOT))
                {
                    case "right" -> "3";
                    case "middle" -> "2";
                    default -> "1";
                };
                run(List.of(xdotool, "mousemove", String.valueOf(x), String.valueOf(y),
                        "click", code), timeout);
            }
            case "mousedown" ->
            {
                run(atPointer(xdotool, args, "mousedown", buttonCode(args.getString("button"))), timeout);
            }
            case "mousemove" ->
            {
                Integer x = args.getInteger("x");
                Integer y = args.getInteger("y");
                if (x == null || y == null)
                {
                    throw new ServiceException("移动需要 x 与 y");
                }
                run(List.of(xdotool, "mousemove", String.valueOf(x), String.valueOf(y)),
                        timeout);
            }
            case "mouseup" ->
            {
                run(atPointer(xdotool, args, "mouseup", buttonCode(args.getString("button"))), timeout);
            }
            case "dblclick" ->
            {
                Integer x = args.getInteger("x");
                Integer y = args.getInteger("y");
                if (x != null && y != null)
                {
                    run(List.of(xdotool, "mousemove", String.valueOf(x), String.valueOf(y)),
                            timeout);
                }
                run(List.of(xdotool, "click", "--repeat", "2", "--delay", "80",
                        buttonCode(args.getString("button"))), timeout);
            }
            case "move" ->
            {
                Integer x = args.getInteger("x");
                Integer y = args.getInteger("y");
                if (x == null || y == null)
                {
                    throw new ServiceException("移动需要 x 与 y");
                }
                run(List.of(xdotool, "mousemove", String.valueOf(x), String.valueOf(y)),
                        timeout);
            }
            case "wheel" ->
            {
                int dy = args.getIntValue("deltaY", 0);
                if (dy == 0)
                {
                    return new JSONObject();
                }
                // X11 没有"滚动"这个概念:滚轮就是按键 4(上)/ 5(下)
                String code = dy > 0 ? "5" : "4";
                int repeat = Math.min(10, Math.max(1, Math.abs(dy) / 120));
                // 滚的是指针下面那个窗口:同样要先移过去
                run(atPointer(xdotool, args, "click", "--repeat", String.valueOf(repeat), code), timeout);
            }
            case "type" ->
            {
                String text = args.getString("text");
                if (text == null || text.isEmpty())
                {
                    return new JSONObject();
                }
                run(List.of(xdotool, "type", "--delay", "30", "--", text),
                        Math.max(10_000L, text.length() * 200L));
            }
            case "key" ->
            {
                String key = args.getString("key");
                if (key == null || key.isBlank())
                {
                    throw new ServiceException("key 不能为空");
                }
                run(List.of(xdotool, "key", "--", key), timeout);
            }
            default -> throw new ServiceException("不支持的输入类型: " + type);
        }

        JSONObject out = new JSONObject();
        out.put("status", "ok");
        out.put("type", type);
        out.put("source", "desktop");
        return out;
    }

    /**
     * 先把鼠标移到 (x,y) 再执行动作(xdotool 支持一条命令里串着写)。
     *
     * <p>xdotool 的 mousedown / mouseup / click 都落在「鼠标此刻所在处」,不看参数里的坐标:
     * 不先移过去,面板上点哪儿都会按在鼠标上一次停留的地方 —— 右键菜单弹在任务栏上、
     * 左键点到别的窗口。没带坐标的调用保持原样。
     *
     * <p><b>别加 {@code --sync}</b>:它会等到指针真的到达目标点才返回,而 Chromium 的原生
     * 菜单一开就抓住指针、把之后的 warp 重定向掉 —— 于是每次带坐标的输入都要等到 15 秒
     * 超时,面板上表现成「右键之后鼠标卡住、菜单项点不动」。X 的请求本身保序,同一个
     * xdotool 进程里 move 在前、按键在后就够,不需要等它落地。
     */
    static List<String> atPointer(String xdotool, JSONObject args, String... action)
    {
        List<String> command = new ArrayList<>();
        command.add(xdotool);
        Integer x = args.getInteger("x");
        Integer y = args.getInteger("y");
        if (x != null && y != null)
        {
            command.addAll(List.of("mousemove", String.valueOf(x), String.valueOf(y)));
        }
        command.addAll(List.of(action));
        return command;
    }

    /** xdotool 的键位编号:左 1 / 中 2 / 右 3(与 CDP 的 1/4/2 恰好不同,别混) */
    private static String buttonCode(String button)
    {
        return switch (button == null ? "left" : button.toLowerCase(Locale.ROOT))
        {
            case "right" -> "3";
            case "middle" -> "2";
            default -> "1";
        };
    }

    /**
     * 只取像素、不落盘 —— 给「云电脑」实时画面面板用。
     *
     * <p>与 {@link #screenshot()} 分开:实时画面每 2 秒刷一次,写工作区会把
     * outputs/ 塞满几十份副本。
     */
    public byte[] screenshotBytes()
    {
        assertAgentControl();
        String scrot = requireBinary(props.getDesktop().getScrotBin(), "scrot",
                "桌面截图需要 scrot(apt install scrot)");
        Path tmp = Path.of("/tmp", "cloudbox-live-" + UUID.randomUUID() + ".png");
        try
        {
            run(List.of(scrot, "-o", tmp.toAbsolutePath().toString()),
                    props.getDesktop().getScreenshotTimeoutMs());
            assertFileWritten(tmp);
            return Files.readAllBytes(tmp);
        }
        catch (IOException e)
        {
            throw new ServiceException("读取桌面截图失败: " + e.getMessage());
        }
        finally
        {
            try
            {
                Files.deleteIfExists(tmp);
            }
            catch (IOException ignored)
            {
                // 临时文件删不掉不影响结果
            }
        }
    }

    /**
     * 桌面分辨率 —— 面板把点击位置换算成屏幕坐标时要用。
     *
     * <p>别拿浏览器视口(1280x800)去套桌面:Xvnc 这块屏是 752x529,
     * 用错会让面板里的点击整体偏移,越往右下偏得越多。
     *
     * @return {width, height};取不到时返回 null
     */
    public int[] displaySize()
    {
        try
        {
            String xdotool = requireBinary(props.getDesktop().getXdotoolBin(), "xdotool",
                    "读取桌面分辨率需要 xdotool(apt install xdotool)");
            String output = run(List.of(xdotool, "getdisplaygeometry"),
                    props.getBrowser().getActionTimeoutMs());
            String[] parts = output.trim().split("\\s+");
            if (parts.length >= 2)
            {
                return new int[] { Integer.parseInt(parts[0]), Integer.parseInt(parts[1]) };
            }
        }
        catch (RuntimeException e)
        {
            log.debug("读取桌面分辨率失败: {}", e.getMessage());
        }
        return null;
    }

    /**
     * 浏览器窗口在屏幕上的矩形。
     *
     * <p><b>为什么需要这一档</b>:CDP 只截「网页内容」—— 标签栏、地址栏、Chromium 自己的
     * 右键菜单都不在里面,所以面板做不出「真右键」。要看这些,只能截 X11 上那个窗口。
     *
     * <p>窗口可能比屏幕还大(1280x800 的窗口开在 825x620 的屏上),所以这里返回的是
     * X11 给的真实几何;截屏与坐标换算都以它为准,不要拿视口尺寸去套。
     *
     * @return {x, y, width, height};找不到窗口时返回 null
     */
    public int[] windowRect()
    {
        try
        {
            String xdotool = requireBinary(props.getDesktop().getXdotoolBin(), "xdotool",
                    "定位浏览器窗口需要 xdotool(apt install xdotool)");
            String id = bestWindowId(xdotool);
            if (id == null)
            {
                return null;
            }
            // 被最小化的窗口也要能截:map 一下(已映射时是空操作)
            try
            {
                run(List.of(xdotool, "windowmap", id), props.getBrowser().getActionTimeoutMs());
            }
            catch (RuntimeException e)
            {
                log.debug("映射浏览器窗口失败: {}", e.getMessage());
            }
            String output = run(List.of(xdotool, "getwindowgeometry", "--shell", id),
                    props.getBrowser().getActionTimeoutMs());
            int x = -1;
            int y = -1;
            int width = -1;
            int height = -1;
            for (String line : output.split("\\R"))
            {
                int eq = line.indexOf('=');
                if (eq <= 0)
                {
                    continue;
                }
                String key = line.substring(0, eq).trim();
                String value = line.substring(eq + 1).trim();
                switch (key)
                {
                    case "X" -> x = Integer.parseInt(value);
                    case "Y" -> y = Integer.parseInt(value);
                    case "WIDTH" -> width = Integer.parseInt(value);
                    case "HEIGHT" -> height = Integer.parseInt(value);
                    default ->
                    {
                        // 其余字段(SCREEN/WINDOW 等)用不到
                    }
                }
            }
            // x/y 可以是负数:窗口常常比屏幕大、或者被 WM 摆到屏幕外一点
            // (这台节点就是 -4,27),拿它们做偏移没问题,截屏侧会夹到可见范围
            if (width <= 0 || height <= 0)
            {
                return null;
            }
            return new int[] { x, y, width, height };
        }
        catch (RuntimeException e)
        {
            log.debug("读取浏览器窗口几何失败: {}", e.getMessage());
            return null;
        }
    }

    /**
     * Chromium 的「主窗口」id。
     *
     * <p><b>不能取第一个</b>:Chromium 会额外开几个辅助窗口(实测有 10x10 和 200x200 的),
     * `xdotool search` 的顺序也不保证 —— 按第一个取,「窗口」档截出来就是一张 200x200 的碎片,
     * 点哪儿都对不上。这里按<b>面积最大</b>挑,并且在它被最小化时顺手 map 回来:
     * 面板要截它,窗口就得是映射状态,否则截到的是它消失后的桌面。
     */
    private String bestWindowId(String xdotool)
    {
        List<List<String>> queries = List.of(
                List.of("search", "--class", "chromium"),
                List.of("search", "--class", "Chromium"),
                List.of("search", "--name", "Chromium"));
        String best = null;
        long bestArea = 0;
        for (List<String> query : queries)
        {
            List<String> command = new ArrayList<>();
            command.add(xdotool);
            command.addAll(query);
            String output;
            try
            {
                output = run(command, props.getBrowser().getActionTimeoutMs());
            }
            catch (RuntimeException e)
            {
                log.debug("xdotool {} 失败: {}", query, e.getMessage());
                continue;
            }
            for (String line : output.split("\\R"))
            {
                String id = line.trim();
                if (id.isEmpty() || !id.chars().allMatch(Character::isDigit))
                {
                    continue;
                }
                int[] rect = geometryOf(xdotool, id);
                if (rect == null)
                {
                    continue;
                }
                long area = (long) rect[2] * rect[3];
                if (area > bestArea)
                {
                    bestArea = area;
                    best = id;
                }
            }
            if (best != null)
            {
                break;
            }
        }
        return best;
    }

    /** @return {x, y, width, height};取不到返回 null */
    private int[] geometryOf(String xdotool, String id)
    {
        String output;
        try
        {
            output = run(List.of(xdotool, "getwindowgeometry", "--shell", id),
                    props.getBrowser().getActionTimeoutMs());
        }
        catch (RuntimeException e)
        {
            return null;
        }
        int x = -1;
        int y = -1;
        int width = -1;
        int height = -1;
        for (String line : output.split("\\R"))
        {
            int eq = line.indexOf('=');
            if (eq <= 0)
            {
                continue;
            }
            String key = line.substring(0, eq).trim();
            String value = line.substring(eq + 1).trim();
            try
            {
                switch (key)
                {
                    case "X" -> x = Integer.parseInt(value);
                    case "Y" -> y = Integer.parseInt(value);
                    case "WIDTH" -> width = Integer.parseInt(value);
                    case "HEIGHT" -> height = Integer.parseInt(value);
                    default ->
                    {
                        // SCREEN/WINDOW 等字段用不到
                    }
                }
            }
            catch (NumberFormatException ignored)
            {
                // 某个字段解析不了就跳过,宽高拿不到会走下面的 null
            }
        }
        // x/y 可以是负数(窗口比屏幕大、被 WM 摆出屏幕一点),只有宽高才有意义
        return width <= 0 || height <= 0 ? null : new int[] { x, y, width, height };
    }

    /**
     * 截浏览器窗口(含标签栏、地址栏、原生右键菜单)。
     *
     * <p>用「整屏截图 + 区域裁剪」而不是 {@code scrot -u}(只截焦点窗口):原生右键菜单是
     * 独立的 X 弹层,不属于那个窗口,按窗口截会把它漏掉 —— 而面板要的正是它。
     *
     * <p>区域夹到屏幕范围内:窗口比屏幕大时 {@code scrot -a} 会截出黑边或直接失败。
     */
    public byte[] windowBytes()
    {
        assertAgentControl();
        int[] rect = windowRect();
        if (rect == null)
        {
            throw new ServiceException("找不到浏览器窗口(xdotool search --class chromium)");
        }
        int x = Math.max(0, rect[0]);
        int y = Math.max(0, rect[1]);
        int width = rect[2];
        int height = rect[3];
        int[] screen = displaySize();
        if (screen != null)
        {
            width = Math.min(width, screen[0] - x);
            height = Math.min(height, screen[1] - y);
        }
        if (width <= 0 || height <= 0)
        {
            throw new ServiceException("浏览器窗口不在屏幕可见范围内(x=" + rect[0] + ", y=" + rect[1] + ")");
        }
        String scrot = requireBinary(props.getDesktop().getScrotBin(), "scrot",
                "窗口截图需要 scrot(apt install scrot)");
        Path tmp = Path.of("/tmp", "cloudbox-window-" + UUID.randomUUID() + ".png");
        try
        {
            run(List.of(scrot, "-o", "-a", x + "," + y + "," + width + "," + height,
                    tmp.toAbsolutePath().toString()),
                    props.getDesktop().getScreenshotTimeoutMs());
            assertFileWritten(tmp);
            return Files.readAllBytes(tmp);
        }
        catch (IOException e)
        {
            throw new ServiceException("读取窗口截图失败: " + e.getMessage());
        }
        finally
        {
            try
            {
                Files.deleteIfExists(tmp);
            }
            catch (IOException ignored)
            {
                // 临时文件删不掉不影响结果
            }
        }
    }

    /**
     * 「窗口」档的输入:面板坐标相对窗口左上角,xdotool 只认屏幕坐标,这里补上偏移。
     *
     * <p>不补的后果:窗口不在 (0,0) 时,面板上点哪儿都偏出这段偏移;窗口比屏幕大时
     * 右下角还会点到屏幕外。
     */
    public JSONObject inputWindow(JSONObject args)
    {
        int[] rect = windowRect();
        if (rect == null)
        {
            throw new ServiceException("找不到浏览器窗口,无法定位输入坐标");
        }
        JSONObject shifted = new JSONObject(args);
        Integer x = shifted.getInteger("x");
        Integer y = shifted.getInteger("y");
        if (x != null && y != null)
        {
            shifted.put("x", x + rect[0]);
            shifted.put("y", y + rect[1]);
        }
        JSONObject out = input(shifted);
        out.put("source", "window");
        return out;
    }

    private JSONObject screenshot()
    {
        assertAgentControl();
        String scrot = requireBinary(props.getDesktop().getScrotBin(), "scrot",
                "桌面截图需要 scrot(apt install scrot)");
        String fileName = "desktop-" + UUID.randomUUID() + ".png";
        Path target = WorkspaceOutputs.directory(aiToolProperties).resolve(fileName);

        run(List.of(scrot, "-o", target.toAbsolutePath().toString()),
                props.getDesktop().getScreenshotTimeoutMs());
        assertFileWritten(target);

        JSONObject out = new JSONObject();
        out.put("status", "ok");
        out.put("path", "outputs/" + fileName);
        out.put("bytes", sizeOf(target));
        out.put("display", props.getDesktop().getDisplay());
        return out;
    }

    private JSONObject click(JSONObject args)
    {
        Integer x = args.getInteger("x");
        Integer y = args.getInteger("y");
        if (x == null || y == null)
        {
            throw new ServiceException("vmDesktopClick 需要 x 与 y");
        }
        assertAgentControl();
        String xdotool = requireBinary(props.getDesktop().getXdotoolBin(), "xdotool",
                "桌面点击需要 xdotool(apt install xdotool)");
        String button = args.getString("button");
        String buttonCode = switch (button == null ? "left" : button.toLowerCase(Locale.ROOT))
        {
            case "right" -> "3";
            case "middle" -> "2";
            default -> "1";
        };
        run(List.of(xdotool, "mousemove", String.valueOf(x), String.valueOf(y),
                "click", buttonCode), props.getBrowser().getActionTimeoutMs());

        JSONObject out = new JSONObject();
        out.put("status", "ok");
        out.put("x", x);
        out.put("y", y);
        out.put("button", button == null ? "left" : button);
        return out;
    }

    private JSONObject type(JSONObject args)
    {
        String text = args.getString("text");
        if (text == null || text.isEmpty())
        {
            throw new ServiceException("vmDesktopType 缺少 text");
        }
        assertAgentControl();
        String xdotool = requireBinary(props.getDesktop().getXdotoolBin(), "xdotool",
                "桌面输入需要 xdotool(apt install xdotool)");
        // --delay 让目标应用来得及处理每个按键:0 延迟在 Electron/Java Swing 上会丢字
        run(List.of(xdotool, "type", "--delay", "30", "--", text),
                Math.max(10_000L, text.length() * 200L));

        JSONObject out = new JSONObject();
        out.put("status", "ok");
        out.put("chars", text.length());
        if (text.chars().anyMatch(c -> c > 127))
        {
            out.put("warning", "文本含非 ASCII 字符,xdotool 可能丢字;中文内容建议改用浏览器工具");
        }
        return out;
    }

    private JSONObject key(JSONObject args)
    {
        String key = args.getString("key");
        if (key == null || key.isBlank())
        {
            throw new ServiceException("vmDesktopKey 缺少 key");
        }
        assertAgentControl();
        String xdotool = requireBinary(props.getDesktop().getXdotoolBin(), "xdotool",
                "桌面按键需要 xdotool(apt install xdotool)");
        run(List.of(xdotool, "key", "--", key), props.getBrowser().getActionTimeoutMs());

        JSONObject out = new JSONObject();
        out.put("status", "ok");
        out.put("key", key);
        return out;
    }

    // ------------------------------------------------------------------ 护栏

    /** 有人正在操作桌面时拒绝 agent 输入;锁文件为空或过期则放行 */
    private void assertAgentControl()
    {
        String file = props.getDesktop().getControlLockFile();
        if (file == null || file.isBlank())
        {
            return;
        }
        Path lock = Path.of(file);
        if (!Files.isRegularFile(lock))
        {
            return;
        }
        try
        {
            String content = Files.readString(lock).trim();
            if (content.isEmpty())
            {
                return;
            }
            String[] parts = content.split("\\s+");
            long since = Long.parseLong(parts[parts.length - 1]);
            long age = System.currentTimeMillis() / 1000L - since;
            if (age <= props.getDesktop().getControlLockSeconds())
            {
                throw new ServiceException("当前有人正在操作桌面,agent 输入已暂停;"
                        + "请等待对方交还控制权后重试");
            }
        }
        catch (NumberFormatException e)
        {
            log.debug("控制锁内容无法解析,按无人接管处理: {}", file);
        }
        catch (IOException e)
        {
            log.warn("读取控制锁失败,按无人接管处理: {}", e.getMessage());
        }
    }

    private String requireBinary(String configured, String fallback, String message)
    {
        String bin = configured == null || configured.isBlank() ? fallback : configured;
        try
        {
            Process process = new ProcessBuilder("which", bin)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
            if (process.waitFor(3, TimeUnit.SECONDS) && process.exitValue() == 0)
            {
                return bin;
            }
            process.destroyForcibly();
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
        }
        catch (IOException ignored)
        {
        }
        throw new ServiceException("云电脑节点缺少 " + bin + ":" + message);
    }

    private static void assertFileWritten(Path target)
    {
        try
        {
            if (!Files.isRegularFile(target) || Files.size(target) <= 0)
            {
                throw new ServiceException("截图未生成,scrot 可能未拿到 X display(DISPLAY="
                        + System.getenv().getOrDefault("DISPLAY", "未设置") + ")");
            }
        }
        catch (IOException e)
        {
            throw new ServiceException("检查截图失败: " + e.getMessage());
        }
    }

    private static long sizeOf(Path target)
    {
        try
        {
            return Files.size(target);
        }
        catch (IOException e)
        {
            return 0L;
        }
    }

    /**
     * 跑一条外部命令并收集输出。
     *
     * <p>必须异步抽干 stdout/stderr:合并进管道后没人读,写满 64KB 缓冲区子进程就永久阻塞,
     * 表现为「白等到超时」(与 ScreenshotToolCallback 里 chromium 的坑同源)。
     */
    private String run(List<String> command, long timeoutMs)
    {
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.environment().put("DISPLAY", props.getDesktop().getDisplay());
        builder.redirectErrorStream(true);
        Process process;
        try
        {
            process = builder.start();
        }
        catch (IOException e)
        {
            throw new ServiceException("无法启动 " + command.get(0) + ": " + e.getMessage());
        }

        ByteArrayOutputStream output = new ByteArrayOutputStream();
        Thread drain = new Thread(() -> {
            try (InputStream in = process.getInputStream())
            {
                byte[] buffer = new byte[4096];
                int read;
                while ((read = in.read(buffer)) >= 0)
                {
                    if (output.size() < 8192)
                    {
                        output.write(buffer, 0, read);
                    }
                }
            }
            catch (IOException ignored)
            {
            }
        }, "cloudbox-exec-drain");
        drain.setDaemon(true);
        drain.start();

        try
        {
            if (!process.waitFor(timeoutMs, TimeUnit.MILLISECONDS))
            {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
                throw new ServiceException(command.get(0) + " 执行超时(" + timeoutMs + "ms)");
            }
            drain.join(1000L);
            int exit = process.exitValue();
            String text = output.toString(StandardCharsets.UTF_8).trim();
            if (exit != 0)
            {
                throw new ServiceException(command.get(0) + " 退出码=" + exit
                        + (text.isEmpty() ? "" : ": " + text));
            }
            return text;
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
            throw new ServiceException("命令被中断");
        }
    }
}
