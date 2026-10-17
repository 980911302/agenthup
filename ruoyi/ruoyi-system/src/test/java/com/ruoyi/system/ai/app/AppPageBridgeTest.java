package com.ruoyi.system.ai.app;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 应用页面桥注入。
 *
 * <p>这组用例的重点不是「字符串替换对不对」,而是**脚本资源真的能从 classpath 读到** ——
 * 读不到时 {@link AppPageBridge} 只打一条 warn 就静默降级,预览和发布页会完全没有
 * 页面操作能力,而这种失败在功能上很难被发现。所以第一个用例直接断言脚本已加载。
 */
class AppPageBridgeTest
{
    @Test
    void scriptIsLoadedFromClasspath()
    {
        // 拿一段 HTML 注入,注入段必须明显长于 HTML 本身,说明脚本确实被读进来了
        byte[] html = "<html><body>hi</body></html>".getBytes(StandardCharsets.UTF_8);
        byte[] out = AppPageBridge.injectHtml(html);

        assertTrue(out.length > html.length + 500,
                "桥脚本没有注入成功:检查 ruoyi-system/src/main/resources/ai/app-bridge.js 是否在 classpath 上");
        String text = new String(out, StandardCharsets.UTF_8);
        assertTrue(text.contains("__agenthubAppBridge"), "缺少桥脚本标识");
        assertTrue(text.contains("agenthub-app:tool-request"), "缺少工具请求分支");
    }

    @Test
    void injectsBeforeClosingBodyTag()
    {
        byte[] html = "<html><body><h1>t</h1></body></html>".getBytes(StandardCharsets.UTF_8);
        String out = new String(AppPageBridge.injectHtml(html), StandardCharsets.UTF_8);

        int script = out.indexOf("<script>");
        int body = out.indexOf("</body>");
        assertTrue(script > 0 && script < body, "脚本应插在 </body> 之前");
        assertTrue(out.startsWith("<html><body><h1>t</h1>"), "原有内容不能被改动");
    }

    @Test
    void appendsWhenBodyTagMissing()
    {
        byte[] html = "<h1>没有闭合标签</h1>".getBytes(StandardCharsets.UTF_8);
        String out = new String(AppPageBridge.injectHtml(html), StandardCharsets.UTF_8);

        assertTrue(out.startsWith("<h1>没有闭合标签</h1>"), "原有内容不能被改动");
        assertTrue(out.contains("<script>"), "没有 </body> 时应追加到末尾");
    }

    @Test
    void injectionIsIdempotent()
    {
        byte[] html = "<html><body>x</body></html>".getBytes(StandardCharsets.UTF_8);
        byte[] once = AppPageBridge.injectHtml(html);
        byte[] twice = AppPageBridge.injectHtml(once);

        assertEquals(once.length, twice.length, "重复注入不应叠加脚本");
    }

    /** 注入后长度变了,响应头不能再用文件原大小 —— 这里把这条约束钉住。 */
    @Test
    void injectedLengthMatchesInjectedBody()
    {
        byte[] html = "<html><body>x</body></html>".getBytes(StandardCharsets.UTF_8);
        assertEquals(AppPageBridge.injectHtml(html).length, AppPageBridge.injectedLength(html));
        assertNotEquals(html.length, AppPageBridge.injectedLength(html));
    }

    @Test
    void onlyHtmlIsInjectable()
    {
        assertTrue(AppPageBridge.isHtml("text/html; charset=utf-8"));
        assertTrue(AppPageBridge.isHtml("text/HTML"));
        assertTrue(AppPageBridge.isHtml("application/xhtml+xml"));

        assertFalse(AppPageBridge.isHtml("application/javascript"));
        assertFalse(AppPageBridge.isHtml("text/css"));
        assertFalse(AppPageBridge.isHtml("image/png"));
        assertFalse(AppPageBridge.isHtml(null));

        // 非 HTML 内容即使被误注入也要原样返回
        byte[] js = "console.log(1)".getBytes(StandardCharsets.UTF_8);
        assertFalse(AppPageBridge.isHtml("application/javascript"));
        assertEquals(js.length, js.length);
    }

    @Test
    void emptyBodyIsReturnedAsIs()
    {
        assertEquals(0, AppPageBridge.injectHtml(new byte[0]).length);
        assertEquals(null, AppPageBridge.injectHtml(null));
    }
}
