package com.ruoyi.ai.contract.event;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;

/**
 * @deprecated 请使用独立协议 SDK 中的 {@link com.agenthub.protocol.event.RunEventEnvelope}。
 */
@Deprecated(forRemoval = false)
public record RunEventEnvelope(
        String specversion,
        String type,
        String id,
        Instant time,
        String subject,
        long sequence,
        JsonNode data)
{
    public static final String SPEC_VERSION = com.agenthub.protocol.event.RunEventEnvelope.SPEC_VERSION;

    public RunEventEnvelope
    {
        if (!SPEC_VERSION.equals(specversion))
        {
            throw new IllegalArgumentException("不支持的事件协议版本: " + specversion);
        }
        if (type == null || type.isBlank() || id == null || id.isBlank()
                || subject == null || subject.isBlank() || sequence < 1)
        {
            throw new IllegalArgumentException("运行事件缺少必填字段");
        }
        time = time == null ? Instant.now() : time;
    }

    public com.agenthub.protocol.event.RunEventEnvelope toProtocolEvent()
    {
        return new com.agenthub.protocol.event.RunEventEnvelope(
                specversion, type, id, time, subject, sequence, data);
    }
}
