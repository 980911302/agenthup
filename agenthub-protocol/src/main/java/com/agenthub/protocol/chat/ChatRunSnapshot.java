package com.agenthub.protocol.chat;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/** 对外运行快照；时间字段兼容服务端历史上的时间戳与 ISO 字符串。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ChatRunSnapshot(
        String runId,
        String sessionId,
        Long agentId,
        String status,
        String inputText,
        String attachments,
        Long snapshotSeq,
        String errorCode,
        String errorMessage,
        Object startedTime,
        Object finishedTime,
        Object createTime,
        List<Long> skippedSkillIds)
{
    public ChatRunSnapshot
    {
        skippedSkillIds = skippedSkillIds == null ? List.of() : List.copyOf(skippedSkillIds);
    }
}
