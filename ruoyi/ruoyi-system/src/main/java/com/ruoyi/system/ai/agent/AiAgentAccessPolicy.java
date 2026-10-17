package com.ruoyi.system.ai.agent;

import com.ruoyi.system.domain.AiAgent;

/**
 * 智能体可见性策略。
 *
 * <p>两个**正交**的维度:
 * <ul>
 *   <li><b>可见性</b>({@code is_public}):私有智能体仅创建者可见;公共的对所有登录用户可见。
 *       管的是「谁能看见」。</li>
 *   <li><b>用途</b>({@code agent_type},见 {@link AiAgentTypes}):{@code app_runtime}
 *       是应用页面的内部助手,不能出现在任何用户选单/子智能体候选里。管的是「它是什么」。</li>
 * </ul>
 *
 * <p><b>为什么 {@link #canRead} 不排除 app_runtime</b>:同一个方法被
 * {@code ChatRunService} 的顶层准入复用,而应用内助手本身就是要被 run 的 ——
 * 在这里一刀切会让助手永远发不起来。列表侧的排除由
 * {@code AiAgentMapper.selectAiAgentList} 的 SQL 硬保证(见该方法注释),
 * 挂载侧由 {@link #canBeSubAgent} 保证。
 */
public final class AiAgentAccessPolicy
{
    private AiAgentAccessPolicy()
    {
    }

    public static boolean canRead(AiAgent agent, String username)
    {
        if (agent == null)
        {
            return false;
        }
        if ("1".equals(agent.getIsPublic()))
        {
            return true;
        }
        return username != null && username.equals(agent.getCreateBy());
    }

    /** 给 Mapper 设置当前登录用户的列表范围，调用方传入值不可信。 */
    public static void applyListScope(AiAgent query, String username)
    {
        if (query != null)
        {
            query.setAccessUserName(username);
        }
    }

    /** 是否为应用内助手（内部用途）。 */
    public static boolean isAppRuntime(AiAgent agent)
    {
        return agent != null && AiAgentTypes.isAppRuntime(agent.getAgentType());
    }

    /**
     * 能否被挂成别人的子智能体。
     *
     * <p>应用的内部助手不接受被别人挂载 —— 它是某个应用的私有执行体,
     * 挂到别的智能体下等于把内部能力泄漏成通用能力。
     *
     * <p>注意这只是**软校验**:真正的兜底有两道,缺一不可 ——
     * <ol>
     *   <li>{@code AiAgentMapper.selectChildAgentsByAgentId} 的 join 条件(拦列表);</li>
     *   <li>{@code AgentContextFactory.resolveSubAgents} 的过滤(拦装配)。</li>
     * </ol>
     * 原因是 {@code ai_agent_child} 是**无外键的快照表**,历史绑定行不会因为
     * 类型变化而消失,只在一个入口拦是拦不住的。
     */
    public static boolean canBeSubAgent(AiAgent agent)
    {
        return agent != null && !isAppRuntime(agent);
    }
}
