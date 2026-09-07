package com.agenthub.protocol.event;

/** 迁移期 event 字段里的 legacy 类型；新消费者应优先读取 eventV1。 */
public final class LegacyEventTypes
{
    public static final String RUN_STATUS = "run_status";
    public static final String TEXT = "text";
    public static final String REASONING = "reasoning";
    public static final String TOOL_START = "tool_start";
    public static final String TOOL_CONFIRM_REQUIRED = "tool_confirm_required";
    public static final String TOOL_CALL_REQUEST = "tool_call_request";
    public static final String TOOL_END = "tool_end";
    public static final String AGENT_START = "agent_start";
    public static final String AGENT_END = "agent_end";
    public static final String UI = "ui";
    public static final String CONTEXT_CLEANED = "context_cleaned";
    public static final String CONTEXT_OVERFLOW_TRIMMED = "context_overflow_trimmed";
    public static final String MEDIA_GATED = "media_gated";
    public static final String DONE = "done";
    public static final String ERROR = "error";
    public static final String CANCELLED = "cancelled";
    public static final String INTERRUPTED = "interrupted";

    private LegacyEventTypes() { }
}
