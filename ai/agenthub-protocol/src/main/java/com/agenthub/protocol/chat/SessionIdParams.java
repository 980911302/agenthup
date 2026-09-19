package com.agenthub.protocol.chat;

/** {@code chat.session.subscribe/unsubscribe} 参数。 */
public record SessionIdParams(String sessionId)
{
    public SessionIdParams
    {
        if (sessionId == null || sessionId.isBlank()) throw new IllegalArgumentException("sessionId 不能为空");
    }
}
