package com.agenthub.protocol.chat;

public record ReadyNotificationParams(String connectionId, long serverTime)
{
    public ReadyNotificationParams
    {
        if (connectionId == null || connectionId.isBlank())
        {
            throw new IllegalArgumentException("connectionId 不能为空");
        }
    }
}
