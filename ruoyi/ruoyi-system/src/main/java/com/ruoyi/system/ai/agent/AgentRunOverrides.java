package com.ruoyi.system.ai.agent;

import java.util.Arrays;
import java.util.List;
import com.ruoyi.system.tool.channel.ChannelToolDef;

/**
 * 客户端本轮对默认智能体的可控覆盖项。
 *
 * <p>工具、角色和子智能体仍由智能体本身决定；这里只允许经过服务端校验的聊天模型
 * 与技能快照、以及会话行上的渠道工具清单进入执行链路。</p>
 *
 * @param clientType 声明这批渠道工具的端类型(browser_ext / desktop …)。只用于提示词
 *                   的分端措辞:浏览器插件与桌面端的工具用途不同,混用会让模型自述错能力。
 */
public record AgentRunOverrides(String modelCode, Long[] skillIds, List<ChannelToolDef> clientTools,
                                String clientType)
{
    public AgentRunOverrides
    {
        modelCode = modelCode == null || modelCode.isBlank() ? null : modelCode.trim();
        skillIds = skillIds == null ? null : Arrays.stream(skillIds)
                .filter(java.util.Objects::nonNull)
                .distinct()
                .toArray(Long[]::new);
        clientTools = clientTools == null ? List.of() : List.copyOf(clientTools);
        clientType = clientType == null || clientType.isBlank() ? null : clientType.trim();
    }

    public AgentRunOverrides(String modelCode, Long[] skillIds)
    {
        this(modelCode, skillIds, List.of(), null);
    }

    /** 无端类型的老口径:渠道工具清单存在但来源端未知。 */
    public AgentRunOverrides(String modelCode, Long[] skillIds, List<ChannelToolDef> clientTools)
    {
        this(modelCode, skillIds, clientTools, null);
    }

    public static AgentRunOverrides defaults()
    {
        return new AgentRunOverrides(null, null, List.of(), null);
    }
}
