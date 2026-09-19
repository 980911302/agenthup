package com.agenthub.protocol.chat;

import com.fasterxml.jackson.annotation.JsonInclude;

/** {@code chat.tool.result} 参数。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ToolResultParams(
        String runId,
        String callId,
        boolean ok,
        String result,
        String error,
        Long mediaFileId,
        String workspacePath)
{
    public ToolResultParams
    {
        if (runId == null || runId.isBlank()) throw new IllegalArgumentException("runId 不能为空");
        if (callId == null || callId.isBlank()) throw new IllegalArgumentException("callId 不能为空");
    }
}
