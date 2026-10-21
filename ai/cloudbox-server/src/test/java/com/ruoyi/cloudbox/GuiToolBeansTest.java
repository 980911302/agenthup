package com.ruoyi.cloudbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;

import com.ruoyi.cloudbox.browser.CdpClient;
import com.ruoyi.system.tool.AiToolProperties;

/**
 * 工具装配与命名的契约测试。
 *
 * <p><b>为什么单独钉命名</b>:{@code ai_tool.tool_code} 唯一 + Registry last-write-wins,
 * 云电脑工具与插件渠道工具同名会静默互相覆盖 —— 线上表现是「模型调 click,
 * 结果打到了另一套执行体」,排查成本极高。这里用断言把它焊死。
 */
class GuiToolBeansTest
{
    private static final Set<String> EXTENSION_TOOL_NAMES = Set.of(
            "click", "navigate", "readPage", "scroll", "pressKey", "waitFor",
            "fillInput", "screenshotTab", "hover", "readTabs", "listTabs",
            "getPageContent", "findInPage", "switchTab", "fetchWithSession");

    private static List<ToolCallback> tools(boolean desktopEnabled)
    {
        GuiToolBeans beans = new GuiToolBeans();
        CloudboxProperties props = new CloudboxProperties();
        props.getDesktop().setEnabled(desktopEnabled);
        AiToolProperties aiToolProperties = new AiToolProperties();

        // 构造不建连:CdpClient 只在真正发命令时才碰调试端口
        CdpClient cdp = beans.cdpClient(props);
        return beans.guiToolCallbacks(
                beans.browserSession(cdp, props, aiToolProperties),
                beans.desktopTools(aiToolProperties, props),
                props);
    }

    @Test
    void assemblesTwelveToolsWhenDesktopEnabled()
    {
        assertEquals(12, tools(true).size(), "浏览器 8 + 桌面 4");
    }

    @Test
    void desktopCanBeDisabledForHeadlessNodes()
    {
        List<ToolCallback> callbacks = tools(false);
        assertEquals(8, callbacks.size(), "关掉桌面组后只剩浏览器 8 个");
        assertTrue(callbacks.stream()
                .noneMatch(t -> t.getToolDefinition().name().startsWith("vmDesktop")));
    }

    @Test
    void noToolNameCollidesWithExtensionChannelTools()
    {
        List<String> names = tools(true).stream()
                .map(t -> t.getToolDefinition().name())
                .collect(Collectors.toList());

        List<String> collisions = names.stream()
                .filter(EXTENSION_TOOL_NAMES::contains)
                .collect(Collectors.toList());
        assertTrue(collisions.isEmpty(), "与插件渠道工具重名: " + collisions);

        assertTrue(names.stream().allMatch(n -> n.startsWith("vm")), "全部工具必须带 vm 前缀");
    }

    @Test
    void freshCdpClientReportsDisconnected()
    {
        CdpClient cdp = new CdpClient("http://127.0.0.1:9222", 1000);
        try
        {
            assertFalse(cdp.isConnected(), "未连过页面时不应报告已连接");
        }
        finally
        {
            cdp.close();
        }
    }
}
