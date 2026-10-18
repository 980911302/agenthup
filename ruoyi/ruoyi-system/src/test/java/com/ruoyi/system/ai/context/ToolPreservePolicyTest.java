package com.ruoyi.system.ai.context;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 「永不精简」名单的解析。
 *
 * <p>压缩层与溢出兜底层都问这一个组件要名单 —— 它要是解析错了,
 * 技能规则会在某一层被摘掉,模型落进「以为自己加载过技能、规则却没了」。
 */
class ToolPreservePolicyTest
{
    /** 裸 new 必须拿到生产同款默认值,不能是空集(否则单测过了、线上把技能规则摘掉)。 */
    @Test
    void bareInstance_defaultsToLoadSkill()
    {
        assertEquals(Set.of("loadSkill"), new ToolPreservePolicy().preservedToolNames());
    }

    @Test
    void parsesCommaSeparatedAndTrimsBlanks()
    {
        assertEquals(Set.of("loadSkill", "readFile", "grep"),
                policy(" loadSkill , readFile ,, grep , ").preservedToolNames());
    }

    /** 配置清空 = 不豁免任何工具,此时压缩层与兜底层一视同仁。 */
    @Test
    void blankConfig_yieldsEmptySet()
    {
        assertTrue(policy("").preservedToolNames().isEmpty());
        assertTrue(policy("   ").preservedToolNames().isEmpty());
        assertTrue(policy(null).preservedToolNames().isEmpty());
    }

    private static ToolPreservePolicy policy(String config)
    {
        ToolPreservePolicy p = new ToolPreservePolicy();
        ReflectionTestUtils.setField(p, "preserveToolsConfig", config);
        return p;
    }
}
