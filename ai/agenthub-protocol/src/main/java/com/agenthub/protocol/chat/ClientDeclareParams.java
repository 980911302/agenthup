package com.agenthub.protocol.chat;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;

/** {@code chat.session.client.declare} 参数。tools 是客户端可执行工具的 JSON 数组。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ClientDeclareParams(
        String sessionId,
        String clientType,
        String capabilitiesVersion,
        JsonNode tools)
{
    public ClientDeclareParams
    {
        if (sessionId == null || sessionId.isBlank()) throw new IllegalArgumentException("sessionId 不能为空");
        if (capabilitiesVersion == null || capabilitiesVersion.isBlank())
        {
            throw new IllegalArgumentException("capabilitiesVersion 不能为空");
        }
        if (tools != null && !tools.isArray()) throw new IllegalArgumentException("tools 必须是数组");
    }
}
