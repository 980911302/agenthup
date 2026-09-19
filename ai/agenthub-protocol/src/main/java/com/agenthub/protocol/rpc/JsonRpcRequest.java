package com.agenthub.protocol.rpc;

import com.agenthub.protocol.AgentHubProtocol;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.fasterxml.jackson.databind.JsonNode;

/** 客户端请求；id 为空时表示 notification。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonPropertyOrder({"jsonrpc", "id", "method", "params"})
public record JsonRpcRequest(String jsonrpc, JsonNode id, String method, JsonNode params)
{
    public JsonRpcRequest
    {
        if (!AgentHubProtocol.JSON_RPC_VERSION.equals(jsonrpc))
        {
            throw new IllegalArgumentException("仅支持 JSON-RPC 2.0");
        }
        if (method == null || method.isBlank())
        {
            throw new IllegalArgumentException("JSON-RPC method 不能为空");
        }
        if (id != null && !id.isTextual() && !id.isNumber() && !id.isNull())
        {
            throw new IllegalArgumentException("JSON-RPC id 只能是字符串、数字或 null");
        }
        if (params != null && !params.isObject())
        {
            throw new IllegalArgumentException("AgentHub JSON-RPC params 只能是对象");
        }
    }

    public static JsonRpcRequest of(JsonNode id, String method, JsonNode params)
    {
        return new JsonRpcRequest(AgentHubProtocol.JSON_RPC_VERSION, id, method, params);
    }

    public static JsonRpcRequest notification(String method, JsonNode params)
    {
        return of(null, method, params);
    }

    @JsonIgnore
    public boolean isNotification()
    {
        return id == null;
    }
}
