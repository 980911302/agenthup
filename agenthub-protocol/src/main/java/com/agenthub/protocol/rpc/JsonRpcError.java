package com.agenthub.protocol.rpc;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record JsonRpcError(int code, String message, JsonNode data)
{
    public JsonRpcError
    {
        if (message == null || message.isBlank())
        {
            throw new IllegalArgumentException("JSON-RPC error.message 不能为空");
        }
    }
}
