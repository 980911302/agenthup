package com.agenthub.protocol.event;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;

/** {@code chat.event} 与 {@code chat.session.event} 共用的通知参数。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record RunEventNotificationParams(
        String runId,
        String sessionId,
        long seq,
        long timestamp,
        JsonNode event,
        RunEventEnvelope eventV1)
{
    public RunEventNotificationParams
    {
        if (runId == null || runId.isBlank() || sessionId == null || sessionId.isBlank())
        {
            throw new IllegalArgumentException("runId/sessionId 不能为空");
        }
        if (seq < 1 || timestamp < 0) throw new IllegalArgumentException("事件序号或时间非法");
    }
}
