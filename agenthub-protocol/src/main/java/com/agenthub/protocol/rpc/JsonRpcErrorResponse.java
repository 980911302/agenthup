package com.agenthub.protocol.rpc;

import com.agenthub.protocol.AgentHubProtocol;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.fasterxml.jackson.databind.JsonNode;

@JsonPropertyOrder({"jsonrpc", "id", "error"})
public record JsonRpcErrorResponse(String jsonrpc, JsonNode id, JsonRpcError error)
{
    public JsonRpcErrorResponse
    {
        if (!AgentHubProtocol.JSON_RPC_VERSION.equals(jsonrpc))
        {
            throw new IllegalArgumentException("仅支持 JSON-RPC 2.0");
        }
        if (id == null || (!id.isNull() && !id.isTextual() && !id.isNumber()))
        {
            throw new IllegalArgumentException("JSON-RPC 响应 id 非法");
        }
        if (error == null) throw new IllegalArgumentException("JSON-RPC error 不能为空");
    }

    public static JsonRpcErrorResponse of(JsonNode id, int code, String message, JsonNode data)
    {
        return new JsonRpcErrorResponse(AgentHubProtocol.JSON_RPC_VERSION, id,
                new JsonRpcError(code, message, data));
    }
}
