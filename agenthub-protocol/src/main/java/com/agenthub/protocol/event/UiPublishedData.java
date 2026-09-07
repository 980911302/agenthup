package com.agenthub.protocol.event;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record UiPublishedData(
        String name,
        int schemaVersion,
        String eventId,
        JsonNode payload,
        String owner,
        String stepId,
        String parentStepId)
{
    public UiPublishedData
    {
        if (name == null || name.isBlank() || schemaVersion < 1)
        {
            throw new IllegalArgumentException("UI 产物名称或版本非法");
        }
    }
}
