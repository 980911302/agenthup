package com.ruoyi.system.ai.agent;

/**
 * 智能体用途标记取值({@code ai_agent.agent_type})。
 *
 * <p>与 {@code is_public}(可见性)是**正交**的两件事:isPublic 管「谁能看见」,
 * 用途管「它是什么」。
 *
 * <p><b>{@link #APP_RUNTIME} 是内部用途</b> —— 应用页面的助手。它必须从
 * 用户选单、子智能体候选、{@code listAvailableAgents} 里排除
 * (见 {@link AiAgentAccessPolicy}),但**按 id 取行不能排除**:
 * {@code AgentAssemblyCache} 靠 {@code selectAiAgentById} 取行,一旦过滤,
 * 应用内助手装配时会直接抛「智能体不存在」。
 *
 * @author ruoyi
 */
public final class AiAgentTypes
{
    /** 普通智能体(默认):所有常规入口都可见可挂。 */
    public static final String NORMAL = "normal";

    /** 应用搭建:在应用项目会话里改代码。 */
    public static final String APP_BUILDER = "app_builder";

    /** 应用内助手:应用页面里的助手,内部用途,不出现在任何用户选单里。 */
    public static final String APP_RUNTIME = "app_runtime";

    private AiAgentTypes()
    {
    }

    /**
     * 存量空值按普通智能体处理。
     *
     * <p>与 {@code normalizeIsPublic} 同口径:白名单以外的值一律回落
     * {@link #NORMAL},避免脏值让特殊类型「漏」成普通类型或反之。
     */
    public static String normalize(String type)
    {
        if (APP_BUILDER.equals(type) || APP_RUNTIME.equals(type))
        {
            return type;
        }
        return NORMAL;
    }

    /** 是否为应用内助手。空值不算。 */
    public static boolean isAppRuntime(String type)
    {
        return APP_RUNTIME.equals(type);
    }
}
