package com.ruoyi.system.ai.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.redis.core.SessionCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import com.ruoyi.system.domain.AiChatRun;
import com.ruoyi.system.mapper.AiChatRunMapper;

/**
 * 事件总线结构锁:每个事件一次 INCR 拿 seq,seq 之后的 5 个写(EXPIRE/XADD/XTRIM/EXPIRE/PUBLISH)
 * 合并为一次 pipeline;Redis 全挂时本机投递仍存活。该类此前零测试。
 */
class ChatRunEventBrokerTest
{
    private StringRedisTemplate redis;
    private ValueOperations<String, String> valueOps;
    private ApplicationEventPublisher publisher;
    private AiChatRunMapper runMapper;
    private ChatRunInstance instance;
    private ChatRunProjectionService projection;
    private ChatRunEventBroker broker;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp()
    {
        redis = mock(StringRedisTemplate.class);
        valueOps = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(valueOps);
        publisher = mock(ApplicationEventPublisher.class);
        runMapper = mock(AiChatRunMapper.class);
        instance = mock(ChatRunInstance.class);
        when(instance.id()).thenReturn("inst-1");
        projection = mock(ChatRunProjectionService.class);
        broker = new ChatRunEventBroker(redis, publisher, runMapper, instance, projection);
    }

    @Test
    void publish_pipelinesWritesAfterIncr_andDeliversLocally()
    {
        when(valueOps.increment("ai:chat:run:r1:seq")).thenReturn(7L);
        when(projection.project(any())).thenReturn(false);
        String eventJson = "{\"type\":\"text\",\"text\":\"hi\"}";

        ChatRunEventEnvelope out = broker.publish("r1", "s1", eventJson);

        assertEquals(7L, out.getSeq(), "seq 必须来自 Redis INCR");
        // 一次 pipeline 承载全部 seq 之后的写
        verify(redis, times(1)).executePipelined(any(SessionCallback.class));
        // 不允许再出现零散往返:stream/expire/convertAndSend 都必须走 pipeline
        verify(redis, never()).opsForStream();
        verify(redis, never()).expire(anyString(), any(Duration.class));
        verify(redis, never()).convertAndSend(anyString(), anyString());

        ArgumentCaptor<ChatRunEventEnvelope> captor =
                ArgumentCaptor.forClass(ChatRunEventEnvelope.class);
        verify(publisher).publishEvent(captor.capture());
        ChatRunEventEnvelope delivered = captor.getValue();
        assertEquals(7L, delivered.getSeq());
        assertEquals(eventJson, delivered.getEventJson());
        assertEquals("r1", delivered.getRunId());
        assertEquals("s1", delivered.getSessionId());
        assertEquals("inst-1", delivered.getOriginInstanceId());
    }

    /** 终态事件触发投影缓冲与锁的清理,顺序仍在同一临界区内。 */
    @Test
    void publish_terminalEvent_releasesProjection()
    {
        when(valueOps.increment("ai:chat:run:r2:seq")).thenReturn(1L);
        when(projection.project(any())).thenReturn(true);

        broker.publish("r2", "s1", "{\"type\":\"done\"}");

        verify(projection).release("r2");
        verify(publisher).publishEvent(any(ChatRunEventEnvelope.class));
    }

    /** Redis 全挂:序号降级为 DB 高水位 +1,pipeline 失败不挡本机投递。 */
    @Test
    void publish_redisDown_degradesToFallbackSequenceAndLocalDeliveryOnly()
    {
        when(valueOps.increment("ai:chat:run:r3:seq"))
                .thenThrow(new RuntimeException("redis down"));
        when(redis.executePipelined(any(SessionCallback.class)))
                .thenThrow(new RuntimeException("redis down"));
        AiChatRun persisted = new AiChatRun();
        persisted.setLastEventSeq(5L);
        when(runMapper.selectAiChatRunById("r3")).thenReturn(persisted);
        when(projection.project(any())).thenReturn(false);

        ChatRunEventEnvelope out = broker.publish("r3", "s1", "{\"type\":\"text\",\"text\":\"x\"}");

        assertEquals(6L, out.getSeq(), "降级序号 = DB 高水位 + 1");
        verify(publisher).publishEvent(any(ChatRunEventEnvelope.class));
    }

    /**
     * 回归:Redis 故障期间本机降级序号走得更远,恢复后绝不能复用已发过的号。
     *
     * <p>旧实现取 {@code max(本地高水位, INCR 结果)}:本地降级已发过 6、7,Redis 恢复后
     * INCR 落回故障前水位返回 6,取 max 得到 7 —— 第 3 条事件拿到和第 2 条相同的 seq。
     * 前端回放按 {@code seq > afterSeq} 过滤,同号事件必然永久丢一条。
     */
    @Test
    void publish_afterRedisRecovers_neverReusesDegradedSequence()
    {
        when(valueOps.increment("ai:chat:run:r4:seq"))
                .thenThrow(new RuntimeException("redis down"));
        when(redis.executePipelined(any(SessionCallback.class)))
                .thenThrow(new RuntimeException("redis down"));
        AiChatRun persisted = new AiChatRun();
        persisted.setLastEventSeq(5L);
        when(runMapper.selectAiChatRunById("r4")).thenReturn(persisted);
        when(projection.project(any())).thenReturn(false);

        assertEquals(6L, broker.publish("r4", "s1", "{\"type\":\"text\",\"text\":\"a\"}").getSeq());
        assertEquals(7L, broker.publish("r4", "s1", "{\"type\":\"text\",\"text\":\"b\"}").getSeq());

        // Redis 恢复:INCR 返回 6,而这个号在降级期间已经被用掉了。
        // 必须用 doReturn:when(mock.method()) 会真实调用该方法,而它此刻被 stub 成抛异常。
        doReturn(6L).when(valueOps).increment("ai:chat:run:r4:seq");

        long seq = broker.publish("r4", "s1", "{\"type\":\"text\",\"text\":\"c\"}").getSeq();

        assertTrue(seq > 7L, "恢复后必须严格大于本机已发布的最大序号, got=" + seq);
        // 还要把 Redis 追到新水位,否则下一次 INCR 仍会落在已用过的号上
        verify(valueOps).set("ai:chat:run:r4:seq", String.valueOf(seq), Duration.ofHours(24));
    }
}
