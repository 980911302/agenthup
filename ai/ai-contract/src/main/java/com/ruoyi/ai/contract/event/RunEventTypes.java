package com.ruoyi.ai.contract.event;

/** @deprecated 请使用独立协议 SDK 中的 {@link com.agenthub.protocol.event.RunEventTypes}。 */
@Deprecated(forRemoval = false)
public final class RunEventTypes
{
    public static final String STARTED = com.agenthub.protocol.event.RunEventTypes.STARTED;
    public static final String STATUS_CHANGED = com.agenthub.protocol.event.RunEventTypes.STATUS_CHANGED;
    public static final String TEXT_DELTA = com.agenthub.protocol.event.RunEventTypes.TEXT_DELTA;
    public static final String REASONING_DELTA = com.agenthub.protocol.event.RunEventTypes.REASONING_DELTA;
    public static final String TOOL_STARTED = com.agenthub.protocol.event.RunEventTypes.TOOL_STARTED;
    public static final String TOOL_CONFIRMATION_REQUIRED = com.agenthub.protocol.event.RunEventTypes.TOOL_CONFIRMATION_REQUIRED;
    public static final String TOOL_CALL_REQUESTED = com.agenthub.protocol.event.RunEventTypes.TOOL_CALL_REQUESTED;
    public static final String TOOL_COMPLETED = com.agenthub.protocol.event.RunEventTypes.TOOL_COMPLETED;
    public static final String AGENT_STARTED = com.agenthub.protocol.event.RunEventTypes.AGENT_STARTED;
    public static final String AGENT_COMPLETED = com.agenthub.protocol.event.RunEventTypes.AGENT_COMPLETED;
    public static final String UI_PUBLISHED = com.agenthub.protocol.event.RunEventTypes.UI_PUBLISHED;
    public static final String CONTEXT_COMPACTED = com.agenthub.protocol.event.RunEventTypes.CONTEXT_COMPACTED;
    public static final String MEDIA_GATED = com.agenthub.protocol.event.RunEventTypes.MEDIA_GATED;
    public static final String COMPLETED = com.agenthub.protocol.event.RunEventTypes.COMPLETED;
    public static final String FAILED = com.agenthub.protocol.event.RunEventTypes.FAILED;
    public static final String CANCELLED = com.agenthub.protocol.event.RunEventTypes.CANCELLED;
    public static final String INTERRUPTED = com.agenthub.protocol.event.RunEventTypes.INTERRUPTED;

    private RunEventTypes() { }
}
