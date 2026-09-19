package com.agenthub.protocol.rpc;

import com.agenthub.protocol.AgentHubProtocol;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.fasterxml.jackson.databind.JsonNode;

@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonPropertyOrder({"jsonrpc", "method", "params"})
public record JsonRpcNotification(String jsonrpc, String method, JsonNode params)
{
    public JsonRpcNotification
    {
        if (!AgentHubProtocol.JSON_RPC_VERSION.equals(jsonrpc))
        {
            throw new IllegalArgumentException("仅支持 JSON-RPC 2.0");
        }
        if (method == null || method.isBlank())
        {
            throw new IllegalArgumentException("JSON-RPC method 不能为空");
        }
    }

    public static JsonRpcNotification of(String method, JsonNode params)
    {
        return new JsonRpcNotification(AgentHubProtocol.JSON_RPC_VERSION, method, params);
    }
}
