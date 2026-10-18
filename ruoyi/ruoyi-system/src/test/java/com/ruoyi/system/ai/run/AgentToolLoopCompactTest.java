package com.ruoyi.system.ai.run;

import com.ruoyi.system.ai.memory.DbChatMemory;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 压缩后重建消息列表的兜底不变量。
 *
 * <p>压缩的产物只在持久层(一条 SUMMARY 行 + 覆盖边界),所以压完必须重读。
 * 重读失败时<b>绝不能</b>把上下文换成只剩 system 的空壳 —— 那是让模型失忆,不是省 token。
 */
class AgentToolLoopCompactTest
{
    /** 正常路径:system 前缀原样搬(KV-cache 前缀靠它),其后接持久层重读的历史。 */
    @Test
    void rebuild_keepsSystemPrefixThenStoreHistory()
    {
        SystemMessage system = new SystemMessage("你是助手");
        List<Message> before = List.of(system, new UserMessage("旧问"),
                new AssistantMessage("旧答"));
        List<Message> stored = List.of(new UserMessage("【前情提要】之前聊过 A"),
                new UserMessage("新问"));

        List<Message> rebuilt = loopWithHistory(stored).rebuildAfterCompact(before, "conv-1");

        assertEquals(3, rebuilt.size());
        assertSame(system, rebuilt.get(0), "system 必须是原来那个实例,顺序与内容都不能变");
        assertEquals("【前情提要】之前聊过 A", rebuilt.get(1).getText());
        assertEquals("新问", rebuilt.get(2).getText());
    }

    /** 重读为空:返回 null,调用方保留未压缩的原列表(后面还有 OverflowGuard 兜)。 */
    @Test
    void rebuild_emptyHistory_returnsNullSoCallerKeepsOriginal()
    {
        List<Message> before = List.of(new SystemMessage("你是助手"), new UserMessage("问"));
        assertNull(loopWithHistory(List.of()).rebuildAfterCompact(before, "conv-1"));
        assertNull(loopWithHistory(null).rebuildAfterCompact(before, "conv-1"));
    }

    /** 重读抛异常(库挂了)同样走保留原列表,不能让压缩把这一轮带崩。 */
    @Test
    void rebuild_storeThrows_returnsNull()
    {
        DbChatMemory memory = mock(DbChatMemory.class);
        when(memory.get("conv-1")).thenThrow(new IllegalStateException("db down"));
        AgentToolLoop loop = new AgentToolLoop();
        ReflectionTestUtils.setField(loop, "chatMemory", memory);

        assertNull(loop.rebuildAfterCompact(
                List.of(new SystemMessage("你是助手"), new UserMessage("问")), "conv-1"));
    }

    /** 多条 system 全部搬走,但遇到第一条非 system 就停 —— 不能把历史里的 user 也当前缀。 */
    @Test
    void rebuild_stopsPrefixScanAtFirstNonSystem()
    {
        List<Message> before = List.of(new SystemMessage("s1"), new SystemMessage("s2"),
                new UserMessage("旧问"), new SystemMessage("不该被当成前缀"));
        List<Message> rebuilt = loopWithHistory(List.of(new UserMessage("新问")))
                .rebuildAfterCompact(before, "conv-1");

        assertEquals(3, rebuilt.size());
        assertEquals("s1", rebuilt.get(0).getText());
        assertEquals("s2", rebuilt.get(1).getText());
        assertEquals("新问", rebuilt.get(2).getText());
    }

    private static AgentToolLoop loopWithHistory(List<Message> history)
    {
        DbChatMemory memory = mock(DbChatMemory.class);
        when(memory.get("conv-1")).thenReturn(history);
        AgentToolLoop loop = new AgentToolLoop();
        ReflectionTestUtils.setField(loop, "chatMemory", memory);
        return loop;
    }
}
