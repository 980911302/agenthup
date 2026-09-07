package com.agenthub.protocol.chat;

/** {@code chat.run.subscribe} 参数；afterSeq 用于断线续传和去重。 */
public record RunSubscribeParams(String runId, long afterSeq)
{
    public RunSubscribeParams
    {
        if (runId == null || runId.isBlank()) throw new IllegalArgumentException("runId 不能为空");
        if (afterSeq < 0) throw new IllegalArgumentException("afterSeq 不能为负数");
    }
}
