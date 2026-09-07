package com.agenthub.protocol.chat;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;

/** {@code chat.run.create} 参数。null 与空数组在 kbIds/skillIds 上语义不同，必须保留。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record CreateRunParams(
        String sessionId,
        Long agentId,
        String message,
        List<AttachmentInput> attachments,
        String clientRequestId,
        List<Long> kbIds,
        Long modelId,
        List<Long> skillIds,
        Long projectId,
        String clientType,
        String capabilitiesVersion,
        JsonNode clientTools)
{
    public CreateRunParams
    {
        requireText(sessionId, "sessionId");
        attachments = attachments == null ? List.of() : List.copyOf(attachments);
        kbIds = kbIds == null ? null : List.copyOf(kbIds);
        skillIds = skillIds == null ? null : List.copyOf(skillIds);
        if (clientTools != null && !clientTools.isArray())
        {
            throw new IllegalArgumentException("clientTools 必须是数组");
        }
    }

    private static void requireText(String value, String name)
    {
        if (value == null || value.isBlank())
        {
            throw new IllegalArgumentException(name + " 不能为空");
        }
    }
}
