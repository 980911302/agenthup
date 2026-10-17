package com.ruoyi.system.ai.agent;

import org.junit.jupiter.api.Test;
import com.ruoyi.system.domain.AiAgent;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AiAgentAccessPolicyTest
{
    @Test
    void privateAgentIsVisibleOnlyToItsCreator()
    {
        AiAgent agent = agent("alice", "0");

        assertTrue(AiAgentAccessPolicy.canRead(agent, "alice"));
        assertFalse(AiAgentAccessPolicy.canRead(agent, "bob"));
        assertFalse(AiAgentAccessPolicy.canRead(agent, null));
    }

    @Test
    void publicAgentIsVisibleToEveryLoggedInUser()
    {
        assertTrue(AiAgentAccessPolicy.canRead(agent("alice", "1"), "bob"));
    }

    /**
     * 应用内助手是应用的私有执行体,不能被挂成别人的子智能体。
     *
     * <p>这里只覆盖策略判定;真正的兜底还有两道(SQL 的
     * selectChildAgentsByAgentId、装配期的 resolveSubAgents)—— 因为
     * ai_agent_child 是无外键的快照表,历史绑定行不会随类型变化消失。
     */
    @Test
    void appRuntimeAgentCanNotBeSubAgent()
    {
        AiAgent runtime = agent("alice", "0");
        runtime.setAgentType(AiAgentTypes.APP_RUNTIME);
        assertFalse(AiAgentAccessPolicy.canBeSubAgent(runtime));
        assertTrue(AiAgentAccessPolicy.isAppRuntime(runtime));

        // 可读性刻意不受用途影响:ChatRunService 的顶层准入复用 canRead,
        // 而应用内助手本身就是要被 run 的。
        assertTrue(AiAgentAccessPolicy.canRead(runtime, "alice"));
    }

    @Test
    void normalAndBuilderAgentsCanBeSubAgent()
    {
        AiAgent normal = agent("alice", "0");
        assertTrue(AiAgentAccessPolicy.canBeSubAgent(normal));
        assertFalse(AiAgentAccessPolicy.isAppRuntime(normal));

        AiAgent builder = agent("alice", "0");
        builder.setAgentType(AiAgentTypes.APP_BUILDER);
        assertTrue(AiAgentAccessPolicy.canBeSubAgent(builder));

        // 存量空值按普通智能体处理,不能被误判成内部助手
        AiAgent legacy = agent("alice", "0");
        legacy.setAgentType(null);
        assertTrue(AiAgentAccessPolicy.canBeSubAgent(legacy));

        assertFalse(AiAgentAccessPolicy.canBeSubAgent(null));
    }

    @Test
    void normalizeFallsBackToNormalForBlankAndUnknownValues()
    {
        assertTrue(AiAgentTypes.NORMAL.equals(AiAgentTypes.normalize(null)));
        assertTrue(AiAgentTypes.NORMAL.equals(AiAgentTypes.normalize("")));
        assertTrue(AiAgentTypes.NORMAL.equals(AiAgentTypes.normalize("whatever")));
        assertTrue(AiAgentTypes.APP_RUNTIME.equals(AiAgentTypes.normalize(AiAgentTypes.APP_RUNTIME)));
        assertTrue(AiAgentTypes.APP_BUILDER.equals(AiAgentTypes.normalize(AiAgentTypes.APP_BUILDER)));
    }

    private static AiAgent agent(String createBy, String isPublic)
    {
        AiAgent agent = new AiAgent();
        agent.setCreateBy(createBy);
        agent.setIsPublic(isPublic);
        return agent;
    }
}
