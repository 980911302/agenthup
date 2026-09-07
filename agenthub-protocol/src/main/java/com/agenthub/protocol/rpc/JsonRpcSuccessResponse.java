package com.agenthub.protocol.rpc;

import com.agenthub.protocol.AgentHubProtocol;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.fasterxml.jackson.databind.JsonNode;

@JsonPropertyOrder({"jsonrpc", "id", "result"})
public record JsonRpcSuccessResponse(String jsonrpc, JsonNode id, JsonNode result)
{
    public JsonRpcSuccessResponse
    {
        if (!AgentHubProtocol.JSON_RPC_VERSION.equals(jsonrpc))
        {
            throw new IllegalArgumentException("仅支持 JSON-RPC 2.0");
        }
        if (id == null || (!id.isNull() && !id.isTextual() && !id.isNumber()))
        {
            throw new IllegalArgumentException("JSON-RPC 响应 id 非法");
        }
    }

    public static JsonRpcSuccessResponse of(JsonNode id, JsonNode result)
    {
        return new JsonRpcSuccessResponse(AgentHubProtocol.JSON_RPC_VERSION, id, result);
    }
}
