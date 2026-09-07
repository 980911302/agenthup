package com.agenthub.protocol.event;

import com.fasterxml.jackson.annotation.JsonInclude;

/** 子智能体开始和结束事件的字段并集。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record AgentEventData(
        String name,
        String agentCode,
        String result,
        Boolean ok,
        Long ms,
        String owner,
        String invId,
        String stepId,
        String parentStepId) { }
