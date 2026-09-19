package com.agenthub.protocol.chat;

/** {@code chat.run.get/cancel/unsubscribe} 参数。 */
public record RunIdParams(String runId)
{
    public RunIdParams
    {
        if (runId == null || runId.isBlank()) throw new IllegalArgumentException("runId 不能为空");
    }
}
