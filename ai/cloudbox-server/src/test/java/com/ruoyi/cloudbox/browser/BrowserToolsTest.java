package com.ruoyi.cloudbox.browser;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;

import com.alibaba.fastjson2.JSON;
import com.ruoyi.cloudbox.CloudboxProperties;
import com.ruoyi.system.tool.AiToolProperties;

/**
 * 浏览器工具集的「契约」测试:只钉名字、schema 合法性与纯函数行为,
 * 不连 Chromium(连不上就不该是单测的事)。
 */
class BrowserToolsTest
{
    /** 与浏览器插件冲突的名字:任何一个出现都会在 ai_tool.tool_code 上互相覆盖 */
    private static final Set<String> EXTENSION_TOOL_NAMES = Set.of(
            "click", "navigate", "readPage", "scroll", "pressKey", "waitFor",
            "fillInput", "screenshotTab", "hover", "readTabs", "listTabs");

    private static BrowserSession session()
    {
        CloudboxProperties props = new CloudboxProperties();
        // 构造不建连:CdpClient 只在真正发命令时才去碰调试端口
        return new BrowserSession(new CdpClient("http://127.0.0.1:9222", 1000), props,
                new AiToolProperties());
    }

    @Test
    void exposesEightPrefixedToolsWithValidSchemas()
    {
        List<ToolCallback> tools = BrowserTools.all(session());
        assertEquals(8, tools.size(), "浏览器工具应为 8 个");

        for (ToolCallback tool : tools)
        {
            String name = tool.getToolDefinition().name();
            assertTrue(name.startsWith("vm"), "工具名必须带 vm 前缀: " + name);
            assertFalse(EXTENSION_TOOL_NAMES.contains(name),
                    "工具名与浏览器插件的渠道工具冲突: " + name);

            String schema = tool.getToolDefinition().inputSchema();
            assertNotNull(schema, name + " 缺少 inputSchema");
            assertNotNull(JSON.parse(schema), name + " 的 schema 不是合法 JSON");

            assertNotNull(tool.getToolDefinition().description(), name + " 缺少描述");
        }
    }

    @Test
    void truncationKeepsBothEnds()
    {
        String text = "HEAD-" + "x".repeat(5000) + "-TAIL";
        String truncated = BrowserSession.truncateKeepingEnds(text, 1000);

        assertTrue(truncated.startsWith("HEAD-"), "头部必须保留:模型靠它看结论");
        assertTrue(truncated.endsWith("-TAIL"), "尾部必须保留:那通常是「继续/下一页」的线索");
        assertTrue(truncated.contains("已截断"));
        assertTrue(truncated.length() < text.length());
    }

    @Test
    void shortTextIsNotTruncated()
    {
        assertEquals("hello", BrowserSession.truncateKeepingEnds("hello", 1000));
    }

    @Test
    void parsesModifierCombinationWithoutInsertingText()
    {
        BrowserSession.KeyStroke stroke = BrowserSession.KeyStroke.parse("Control+a");

        assertEquals(2, stroke.modifiers, "Ctrl 的 bitmask 是 2");
        assertEquals(65, stroke.virtualKey, "a 的虚拟键码是 65");
        assertEquals("KeyA", stroke.code);
        assertNull(stroke.text, "带 Ctrl 的组合键不能带 text,否则会多插入一个字符");
    }

    @Test
    void parsesSpecialKeyWithText()
    {
        BrowserSession.KeyStroke stroke = BrowserSession.KeyStroke.parse("Enter");

        assertEquals(13, stroke.virtualKey);
        assertEquals("\r", stroke.text);
        assertEquals("Enter", stroke.code);
    }

    @Test
    void parsesShiftTab()
    {
        BrowserSession.KeyStroke stroke = BrowserSession.KeyStroke.parse("Shift+Tab");

        assertEquals(8, stroke.modifiers);
        assertEquals(9, stroke.virtualKey);
        assertNull(stroke.text);
    }

    @Test
    void rejectsUnknownKey()
    {
        boolean thrown = false;
        try
        {
            BrowserSession.KeyStroke.parse("HyperKey");
        }
        catch (RuntimeException e)
        {
            thrown = true;
            assertTrue(e.getMessage().contains("不认识的按键"));
        }
        assertTrue(thrown, "未知按键必须明确报错,而不是静默什么都不做");
    }
}
