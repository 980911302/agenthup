package com.ruoyi.system.ai.app;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 应用页面桥:把 {@code ai/app-bridge.js} 注入应用 HTML 响应。
 *
 * <p><b>为什么由后端注入</b>:应用是模型/使用者生成的静态站点,不能要求它在业务代码里
 * 手写这套协议。注入只改 HTML 响应,不动应用文件、不动构建产物 —— 存量应用也不用改代码。
 *
 * <p><b>预览页和发布页都要注入</b>。这里踩过一次真坑(baize 的记录):当时只注了预览页,
 * 结果已发布应用里的能力全部超时。两条服务路径都要调 {@link #injectHtml(byte[])}。
 *
 * <p>脚本走**内联**而不是外链:
 * <ul>
 *   <li>预览响应的 CSP 是 {@code sandbox}(不透明源),外链脚本要跨源取,虽然 classic script
 *       允许,但没必要多一次请求和一个匿名端点;</li>
 *   <li>发布页面向公网,少一个可被扫描的静态端点。</li>
 * </ul>
 * 代价是每个 HTML 响应大几 KB —— 一个应用只有一个 index.html,可以接受。
 */
public final class AppPageBridge
{
    private static final Logger log = LoggerFactory.getLogger(AppPageBridge.class);

    /** 脚本内容所在的 classpath 路径。 */
    private static final String SCRIPT_PATH = "ai/app-bridge.js";

    /** 注入标记:幂等用,避免同一份 HTML 被注入两次。 */
    private static final String MARKER = "<!--agenthub-app-bridge-->";

    /** 整个 {@code <script>} 标签,进程内只构造一次。 */
    private static final String SCRIPT_TAG = buildScriptTag();

    private AppPageBridge()
    {
    }

    /**
     * 是否为可注入的 HTML。
     *
     * <p>只看 content-type,不看扩展名 —— 应用可能把入口写成别的名字,
     * 但按 HTML 返回的内容就是要注入的内容。
     */
    public static boolean isHtml(String contentType)
    {
        if (contentType == null)
        {
            return false;
        }
        String lower = contentType.toLowerCase();
        return lower.contains("text/html") || lower.contains("application/xhtml");
    }

    /**
     * 把桥脚本注入 HTML 字节;非 HTML 或已是 UTF-8 无法解析时原样返回。
     *
     * <p>找不到 {@code </body>} 就追加到末尾 —— 少一个闭合标签的页面仍然要能用。
     */
    public static byte[] injectHtml(byte[] html)
    {
        if (html == null || html.length == 0 || SCRIPT_TAG == null)
        {
            return html;
        }
        String text = new String(html, StandardCharsets.UTF_8);
        if (text.contains(MARKER))
        {
            return html;
        }
        int at = indexOfIgnoreCase(text, "</body>");
        String injected = at >= 0
                ? text.substring(0, at) + SCRIPT_TAG + text.substring(at)
                : text + SCRIPT_TAG;
        return injected.getBytes(StandardCharsets.UTF_8);
    }

    /** 注入后的 HTML 长度(响应头要用它,不能再用文件原大小)。 */
    public static long injectedLength(byte[] html)
    {
        return injectHtml(html).length;
    }

    private static String buildScriptTag()
    {
        try (InputStream in = AppPageBridge.class.getClassLoader().getResourceAsStream(SCRIPT_PATH))
        {
            if (in == null)
            {
                log.warn("应用页面桥脚本缺失,预览与发布页将没有页面操作能力: {}", SCRIPT_PATH);
                return null;
            }
            String js = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            // 内联脚本里出现 </script> 会提前结束标签;桥脚本自身不应包含它,这里只做防御
            js = js.replace("</script>", "<\\/script>");
            return MARKER + "<script>" + js + "</script>";
        }
        catch (IOException e)
        {
            log.warn("读取应用页面桥脚本失败: {}", e.getMessage());
            return null;
        }
    }

    private static int indexOfIgnoreCase(String text, String needle)
    {
        int limit = text.length() - needle.length();
        for (int i = 0; i <= limit; i++)
        {
            if (text.regionMatches(true, i, needle, 0, needle.length()))
            {
                return i;
            }
        }
        return -1;
    }
}
