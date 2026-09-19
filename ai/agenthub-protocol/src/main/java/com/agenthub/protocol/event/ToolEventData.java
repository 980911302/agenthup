package com.agenthub.protocol.event;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;

/** 工具开始、确认、客户端调用请求和结束事件的字段并集。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ToolEventData(
        String name,
        String source,
        String args,
        String result,
        Boolean ok,
        Long ms,
        String confirmId,
        String callId,
        String owner,
        String stepId,
        String parentStepId,
        JsonNode attachments) { }
