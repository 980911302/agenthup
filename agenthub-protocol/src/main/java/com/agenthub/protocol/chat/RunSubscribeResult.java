package com.agenthub.protocol.chat;

/** {@code chat.run.subscribe} 返回快照、回放数量和新的消费游标。 */
public record RunSubscribeResult(
        ChatRunSnapshot run,
        int replayed,
        int redelivered,
        long lastSeq)
{
    public RunSubscribeResult
    {
        if (replayed < 0 || redelivered < 0 || lastSeq < 0)
        {
            throw new IllegalArgumentException("订阅计数不能为负数");
        }
    }
}
