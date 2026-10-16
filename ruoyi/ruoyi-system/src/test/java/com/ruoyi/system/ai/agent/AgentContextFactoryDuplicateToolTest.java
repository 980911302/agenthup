package com.ruoyi.system.ai.agent;

import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 同名工具去重:内置 captureScreenshot 与装配期动态生成的那个重名时,
 * Spring AI 的 ToolCallingChatOptions 会抛 Multiple tools with the same name,整轮失败,
 * 装配期必须自己收口(保留先装配的,丢掉后来的)。
 */
class AgentContextFactoryDuplicateToolTest
{
    private static ToolCallback tool(String name)
    {
        return new ToolCallback()
        {
            @Override
            public ToolDefinition getToolDefinition()
            {
                return ToolDefinition.builder().name(name).description("stub").inputSchema("{}").build();
            }

            @Override
            public String call(String toolInput)
            {
                return "ok";
            }
        };
    }

    @Test
    void keepsFirstAndReportsLaterDuplicates()
    {
        List<ToolCallback> tools = new ArrayList<>(List.of(
                tool("bash"), tool("captureScreenshot"), tool("read"), tool("captureScreenshot")));

        List<String> dropped = AgentContextFactory.dropDuplicateToolNames(tools);

        assertEquals(List.of("captureScreenshot"), dropped);
        assertEquals(List.of("bash", "captureScreenshot", "read"),
                tools.stream().map(callback -> callback.getToolDefinition().name()).toList());
    }

    @Test
    void leavesUniqueListUntouched()
    {
        List<ToolCallback> tools = new ArrayList<>(List.of(tool("bash"), tool("read")));

        assertTrue(AgentContextFactory.dropDuplicateToolNames(tools).isEmpty());
        assertEquals(2, tools.size());
    }
}
