package com.agenthub.protocol.event;

public record RunStatusData(String status)
{
    public RunStatusData
    {
        if (status == null || status.isBlank()) throw new IllegalArgumentException("status 不能为空");
    }
}
