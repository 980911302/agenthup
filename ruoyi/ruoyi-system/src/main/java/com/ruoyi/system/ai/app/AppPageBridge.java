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
        return injectHtml(html, null);
    }

    /**
     * 注入桥脚本,并可选地在它之前注入一段应用上下文。
     *
     * <p><b>上下文注入只给已发布的公网页用</b>。公网页是顶层窗口,没有宿主可以
     * postMessage,{@code data.ts} 的 {@code getAppContext()} 会在发出第一个请求
     * <i>之前</i>就 reject(「没有拿到宿主上下文」)—— 光在服务端做数据代理救不了它,
     * 请求压根发不出来。所以这里给它一份上下文,让它照常走自己的数据通道。
     *
     * <p><b>这份上下文里没有真令牌</b>:{@code appToken} 是占位字符串,
     * {@code apiBase} 是同源相对路径,请求落到平台的只读代理上,由服务端换上真令牌
     * (见 AppPublicDataProxy)。看到 HTML 里有 appToken 不要误会成凭证泄漏 ——
     * 它什么都打不开。
     *
     * <p>预览页不要传上下文:它有宿主,拿的是 owner 权限的真令牌,走 postMessage。
     */
    public static byte[] injectHtml(byte[] html, String contextJson)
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
        String payload = SCRIPT_TAG;
        if (contextJson != null && !contextJson.isBlank())
        {
            // 必须排在桥脚本与应用自身脚本之前;应用脚本是 defer/module,
            // 这里的内联同步脚本一定先执行,data.ts 第一次取上下文就能命中
            payload = "<script>window.AGENTHUB_APP_CONTEXT="
                    + contextJson.replace("</script>", "<\\/script>") + ";</script>" + SCRIPT_TAG;
        }
        int at = indexOfIgnoreCase(text, "</body>");
        String injected = at >= 0
                ? text.substring(0, at) + payload + text.substring(at)
                : text + payload;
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
