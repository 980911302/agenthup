package com.agenthub.protocol.event;

/** 已知事件类型到载荷 DTO 的映射；未知扩展事件继续按 JsonNode 处理。 */
public final class RunEventDataTypes
{
    public static Class<?> typeFor(String eventType)
    {
        if (eventType == null) return null;
        return switch (eventType)
        {
            case RunEventTypes.STATUS_CHANGED, RunEventTypes.STARTED -> RunStatusData.class;
            case RunEventTypes.TEXT_DELTA, RunEventTypes.REASONING_DELTA -> TextDeltaData.class;
            case RunEventTypes.TOOL_STARTED, RunEventTypes.TOOL_CONFIRMATION_REQUIRED,
                    RunEventTypes.TOOL_CALL_REQUESTED, RunEventTypes.TOOL_COMPLETED -> ToolEventData.class;
            case RunEventTypes.AGENT_STARTED, RunEventTypes.AGENT_COMPLETED -> AgentEventData.class;
            case RunEventTypes.CONTEXT_COMPACTED -> ContextCompactedData.class;
            case RunEventTypes.MEDIA_GATED -> MediaGatedData.class;
            case RunEventTypes.UI_PUBLISHED -> UiPublishedData.class;
            case RunEventTypes.COMPLETED -> RunCompletedData.class;
            case RunEventTypes.FAILED, RunEventTypes.CANCELLED, RunEventTypes.INTERRUPTED ->
                    RunTerminalData.class;
            default -> null;
        };
    }

    private RunEventDataTypes() { }
}
