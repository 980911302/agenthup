package com.ruoyi.cloudbox;

import java.util.function.Function;

import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.DefaultToolDefinition;
import org.springframework.ai.tool.definition.ToolDefinition;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.common.exception.ServiceException;

/**
 * 把「名字 + 描述 + 内联 JSON Schema + 处理函数」压成一个 {@link ToolCallback}。
 *
 * <p><b>为什么需要它</b>:本模块十几个工具,每个都手写一个实现类会重复四遍样板
 * (定义、两个 call 重载、参数解析)。这里只保留真正有差异的部分 —— schema 与处理逻辑,
 * 与仓库里 FileTools/ShellTool 的「内联 schema 字符串」风格保持一致。
 *
 * <p><b>错误约定</b>:处理函数直接抛 {@link ServiceException}(中文原因),
 * 由 {@code McpCloudboxBootstrap} 统一映射成 MCP 的 {@code isError=true}。
 * 不在工具内返回「失败但 isError=false」——GUI 操作的失败原因对模型有价值。
 */
public final class ToolCallbackAdapter implements ToolCallback
{
    private final String name;
    private final ToolDefinition definition;
    private final Function<JSONObject, String> handler;

    private ToolCallbackAdapter(String name, String description, String inputSchema,
                                Function<JSONObject, String> handler)
    {
        this.name = name;
        this.definition = DefaultToolDefinition.builder()
                .name(name)
                .description(description)
                .inputSchema(inputSchema)
                .build();
        this.handler = handler;
    }

    public static ToolCallback of(String name, String description, String inputSchema,
                                  Function<JSONObject, String> handler)
    {
        return new ToolCallbackAdapter(name, description, inputSchema, handler);
    }

    @Override
    public ToolDefinition getToolDefinition()
    {
        return definition;
    }

    @Override
    public String call(String toolInput)
    {
        return apply(toolInput);
    }

    @Override
    public String call(String toolInput, ToolContext toolContext)
    {
        return apply(toolInput);
    }

    private String apply(String toolInput)
    {
        JSONObject args;
        if (toolInput == null || toolInput.isBlank())
        {
            args = new JSONObject();
        }
        else
        {
            try
            {
                args = JSON.parseObject(toolInput);
            }
            catch (RuntimeException e)
            {
                throw new ServiceException(name + " 参数不是合法 JSON");
            }
        }
        return handler.apply(args);
    }

    @Override
    public String toString()
    {
        return "ToolCallback(" + name + ")";
    }
}
