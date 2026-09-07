package com.ruoyi.ai.runtime.event;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.agenthub.protocol.event.LegacyEventTypes;
import com.agenthub.protocol.event.RunEventEnvelope;
import com.agenthub.protocol.event.RunEventTypes;
import java.time.Instant;

/**
 * 将现有 ChatEventJson 转成标准 v1 信封。
 *
 * <p>迁移期由事件总线同时投递 legacy 与 v1；业务生产者无需一次性改写。</p>
 */
public final class LegacyRunEventAdapter
{
    private static final ObjectMapper MAPPER = new ObjectMapper().findAndRegisterModules();

    private LegacyRunEventAdapter() { }

    public static String toStandardJson(String runId, long sequence, long timestamp,
                                        String legacyEventJson)
    {
        try
        {
            JsonNode parsed = MAPPER.readTree(legacyEventJson);
            ObjectNode data = parsed != null && parsed.isObject()
                    ? ((ObjectNode) parsed).deepCopy() : MAPPER.createObjectNode();
            String legacyType = data.path("type").asText("");
            data.remove("type");
            if (LegacyEventTypes.CONTEXT_OVERFLOW_TRIMMED.equals(legacyType))
            {
                data.put("kind", "overflow_trimmed");
            }
            RunEventEnvelope event = new RunEventEnvelope(
                    RunEventEnvelope.SPEC_VERSION,
                    standardType(legacyType),
                    "evt-" + runId + "-" + sequence,
                    Instant.ofEpochMilli(timestamp),
                    "run/" + runId,
                    sequence,
                    data);
            return MAPPER.writeValueAsString(event);
        }
        catch (Exception ignored)
        {
            return null;
        }
    }

    static String standardType(String legacyType)
    {
        return switch (legacyType)
        {
            case LegacyEventTypes.RUN_STATUS -> RunEventTypes.STATUS_CHANGED;
            case LegacyEventTypes.TEXT -> RunEventTypes.TEXT_DELTA;
            case LegacyEventTypes.REASONING -> RunEventTypes.REASONING_DELTA;
            case LegacyEventTypes.TOOL_START -> RunEventTypes.TOOL_STARTED;
            case LegacyEventTypes.TOOL_CONFIRM_REQUIRED -> RunEventTypes.TOOL_CONFIRMATION_REQUIRED;
            case LegacyEventTypes.TOOL_CALL_REQUEST -> RunEventTypes.TOOL_CALL_REQUESTED;
            case LegacyEventTypes.TOOL_END -> RunEventTypes.TOOL_COMPLETED;
            case LegacyEventTypes.AGENT_START -> RunEventTypes.AGENT_STARTED;
            case LegacyEventTypes.AGENT_END -> RunEventTypes.AGENT_COMPLETED;
            case LegacyEventTypes.UI -> RunEventTypes.UI_PUBLISHED;
            case LegacyEventTypes.CONTEXT_CLEANED, LegacyEventTypes.CONTEXT_OVERFLOW_TRIMMED ->
                    RunEventTypes.CONTEXT_COMPACTED;
            case LegacyEventTypes.MEDIA_GATED -> RunEventTypes.MEDIA_GATED;
            case LegacyEventTypes.DONE -> RunEventTypes.COMPLETED;
            case LegacyEventTypes.ERROR -> RunEventTypes.FAILED;
            case LegacyEventTypes.CANCELLED -> RunEventTypes.CANCELLED;
            case LegacyEventTypes.INTERRUPTED -> RunEventTypes.INTERRUPTED;
            default -> "ai.run.legacy." + (legacyType == null || legacyType.isBlank()
                    ? "unknown" : legacyType.replace('_', '.'));
        };
    }
}
